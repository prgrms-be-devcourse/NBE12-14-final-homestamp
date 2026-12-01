package com.chilsuitjo.back.link.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.link.entity.Link;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.InviteSeat;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.notification.service.InvitePhoneOptOuts;
import com.chilsuitjo.back.notification.service.OptOutSeatJobs;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import com.chilsuitjo.back.notification.service.VerifiedPhoneOwners;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/**
 * 문자 그만 받기({@code OPT_OUT}, 06 NOTI-8a, 03 K) 단계의 저장. 합의: #83 7238461899·7239210425·7253627349.
 *
 * <p><b>쓰기를 {@link #load}에서 한다.</b> 행동을 남길지가 자리 번호를 비운 결과로 정해지는데, 그 결과는 room 포트가 비우면서 알려 준다(미리 보는
 * 읽기 창구가 없음). 그래서 {@link #load}가 잠금 순서대로 번호 잠금 → 회원 확인 → 수신 거부 목록 → 자리 번호 비우기까지 하고 결과를 돌려주며, {@code
 * LinkStopService}가 {@code when}으로 {@link InvitePhoneClearResult#UNCHANGED}면 행동 없이 끝낸다. 같은 트랜잭션이라
 * 뒤에서 실패하면 모두 되돌아간다. pipeline은 호실 잠금 → 호실 단위 거절 → 링크 잠금(접근 검증) → 멱등 조회 → 이 {@code load} 순이라 #83 잠금
 * 순서(호실 → 링크 → 번호 → 회원 확인 → 목록 → 자리)를 지킨다.
 *
 * <p><b>재생에서도 {@code load}가 불린다</b>(pipeline이 단계 하나짜리 재생의 상태를 다시 읽음). 그래서 이 링크의 {@code OPT_OUT} 행동이
 * 이미 있으면 아무것도 쓰지 않고 {@code UNCHANGED}를 돌려준다. 이미 남긴 그만 받기를 다시 누른 것이라, 그 사이 번호 주인이 가입해 거부가 풀렸거나 같은
 * 번호로 다시 초대된 자리가 있어도 옛 링크로 목록·자리를 다시 바꾸지 않는다(다시 그만 받으려면 새로 받은 링크로 누른다).
 *
 * <ul>
 *   <li>인증된 활동 회원의 번호: 목록에 넣지 않고 자리도 건드리지 않는다({@code UNCHANGED}, 03 K "회원이면 문자 설정을 끈 것과 같다"는 로그인 뒤
 *       NOTI-8b 몫)
 *   <li>그 밖: 목록에 넣고(이미 있으면 그대로), 같은 번호로 초대된 다른 호실 자리마다 비우기 줄({@code OPT_OUT_SEAT}, #754, 커밋 뒤
 *       {@code OptOutSeatWorker})을 남긴 뒤, room 포트로 그 링크 자리의 초대 번호가 이 번호면 비운다
 * </ul>
 *
 * <p>번호 잠금의 회원 확인 실패({@code IllegalStateException}, 회원 번호 HMAC을 아직 채우지 않음)는 잡지 않는다. "회원 아님"으로 바꾸면
 * 회원 번호가 목록에 들어간다. 요청은 서버 오류로 끝나고 다시 누르면 된다.
 */
@Component
public class LinkStopStateStore implements StateStore<InvitePhoneClearResult> {

  private final LinkRepository links;
  private final ActionReader actions;
  private final VerifiedPhoneOwners verifiedOwners;
  private final SmsOptOuts optOuts;
  private final InvitePhoneOptOuts invitePhones;
  private final InAppNotifier notifier;
  private final OptOutSeatJobs seatJobs;
  private final Clock clock;

  public LinkStopStateStore(
      LinkRepository links,
      ActionReader actions,
      VerifiedPhoneOwners verifiedOwners,
      SmsOptOuts optOuts,
      InvitePhoneOptOuts invitePhones,
      InAppNotifier notifier,
      OptOutSeatJobs seatJobs,
      Clock clock) {
    this.links = links;
    this.actions = actions;
    this.verifiedOwners = verifiedOwners;
    this.optOuts = optOuts;
    this.invitePhones = invitePhones;
    this.notifier = notifier;
    this.seatJobs = seatJobs;
    this.clock = clock;
  }

  @Override
  public InvitePhoneClearResult load(ActionCommand command) {
    // 접근 검증이 이미 잠근 링크다(같은 트랜잭션이라 다시 잠가도 기다리지 않음)
    Link link = links.findByIdForUpdate(command.target().id()).orElseThrow();
    if (actions.findByTarget(command.target()).stream()
        .anyMatch(action -> action.type() == ActionType.OPT_OUT)) {
      return InvitePhoneClearResult.UNCHANGED;
    }
    String phoneHmac = link.getPhoneHmac();
    if (verifiedOwners.lockAndCheckVerifiedMember(phoneHmac)) {
      return InvitePhoneClearResult.UNCHANGED;
    }
    Instant at = clock.instant().truncatedTo(ChronoUnit.MICROS);
    optOuts.optOutHmac(phoneHmac, at);
    // 다른 호실 자리(#754): 링크 자리 번호를 비우기 전에 찾고(번호 원문이 그 자리에만 있음), 자리마다 줄을 남긴다. 비우기는 커밋 뒤 작업자가
    // 호실마다 따로 한다. 이 트랜잭션이 되돌아가면 줄도 함께 사라진다
    for (InviteSeat seat :
        invitePhones.otherInviteSeats(link.getRoomRecordId(), link.getPartyId(), phoneHmac)) {
      seatJobs.enqueue(link.getId(), seat, at);
    }
    return invitePhones.clearInvitePhoneForOptOut(
        link.getRoomRecordId(), link.getPartyId(), phoneHmac);
  }

  /**
   * 목록·자리는 {@link #load}가 했다. 번호를 비웠으면({@code CLEARED}) 그 링크를 발급한 회원에게 "상대가 문자를 그만 받기로 했어요" 알림을 같은
   * 트랜잭션에 남긴다(03 K, #83 7236500165). {@code CLEARED_QUIET}은 알릴 상대가 없어(거절됨, 초대한 측 탈퇴) 남기지 않는다. 같은
   * 링크를 다시 누르면 pipeline이 재생해 이 메서드가 다시 불리지 않고, 다른 링크로 눌러도 번호가 이미 비어 {@code UNCHANGED}라 알림은 한 번이다.
   * 혼자 진행 이유 {@code OPTED_OUT}은 비운 자리를 {@code SoloRule.direct}가 읽어 연다(#83). 기다리던 요청은 여기서 닫지 않고 기다림
   * 그대로 둔다(#83 (가) 7267644597). 그 요청은 {@code WaitService.canGoSolo}가 수신 거부로 연다.
   *
   * <p>받는 사람은 링크를 발급한 회원이다. MVP에는 자리 교체가 없어(03 B) 발급자가 곧 지금 반대쪽 자리 회원이고, 초대한 측 탈퇴는 room 포트가 자리
   * {@code WITHDRAWN}으로 보고 {@code CLEARED_QUIET}을 준다(자리 교체가 생기면 이 가정을 다시 본다). 알림 저장이 실패하면 같은 트랜잭션이라
   * 수신 거부·번호 비우기·행동도 함께 되돌아가고 요청은 500이다(#106 "원인 업무도 함께 되돌림").
   */
  @Override
  public SavedState save(ActionCommand command, InvitePhoneClearResult next) {
    if (next == InvitePhoneClearResult.CLEARED) {
      Link link = links.findById(command.target().id()).orElseThrow();
      notifier.notify(
          InfoCommand.room(
              link.getIssuedByMemberId(),
              command.roomRecordId(),
              InAppTopic.COUNTERPART_OPTED_OUT));
    }
    return SavedState.unchanged();
  }
}
