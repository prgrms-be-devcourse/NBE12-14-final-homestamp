package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.rule.NoticeResendState;
import com.chilsuitjo.back.notification.rule.NoticeResendState.Block;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.RecipientDirectory;
import com.chilsuitjo.back.notification.service.SmsOptOuts;
import org.springframework.stereotype.Component;

/**
 * 다시 보내기(06 NOTI-6b {@code POST /api/notices/{id}/resend})의 읽기·저장. pipeline이 호실을 잠그고 접근 검증(보낸 측인지)을
 * 마친 뒤 부른다. 잠금은 호실 → 통지 순서다(번호 고치기 취소와 같은 순서, 작업자는 통지 → 아웃박스).
 *
 * <p>{@link #load}는 읽기만 한다. 같은 키로 다시 온 요청도 pipeline이 이것을 다시 부르므로(재생), 막는 이유는 값으로만 돌려주고 거절은 전이가 한다.
 *
 * <p>다시 보낼 수 있는 통지: 응답 요청에 걸린 문자 통지가 최종 실패({@code FAILED})했고, 다시 보낸 통지가 아니며 아직 다시 보내지 않았다(통지마다 한 번,
 * 03 1-1). 그리고 지금도 보낼 상태여야 한다.
 *
 * <ul>
 *   <li>요청이 기다리는 중({@code WAITING}). 답했거나 닫혔으면 보낼 일이 없다
 *   <li>그 요청의 마지막 문자 통지다(요청·재통지·초대, 보내기 전 취소 제외). 보낸 측의 한 줄은 마지막 통지라(NoticeLine) 앞 통지를 다시 보내지 않는다
 *   <li>받는 회원이 그 요청의 서비스 안 알림을 아직 열지 않았다. 열었으면 한 줄이 "열어 봤어요"이고 이미 본 사람에게 문자를 또 보내지 않는다
 *   <li>지금 호실 단계에서 이 종류의 문자를 낸다(거주 종료 뒤 수리 요청 등은 재통지처럼 내지 않음)
 *   <li>받는 자리가 지금도 상대 자리이고 문자를 받을 수 있다: 연결된 회원이면 번호 인증·문자 켬이고 상대 공유 중단이 아니다(거주 종료 요청은 예외, 03 B).
 *       초대한 자리면 번호가 있고 링크가 무효가 아니다(번호를 고쳐 다시 초대했으면 새 초대가 간다). 번호가 수신 거부 목록에 있으면 보내지 않는다(03 K)
 * </ul>
 *
 * <p>보내는 시각·밤 보류·한도·모으기는 아웃박스 작업자가 정한다(다른 문자와 같음). 다시 보낸 통지도 실패하면 "문자가 가지 않음"이 되는 길은 이 클래스가 아니다.
 */
@Component
public class NoticeResendStateStore implements StateStore<NoticeResendState> {

  private final NoticeRepository notices;
  private final ResponseRequestRepository requests;
  private final CounterpartReader counterparts;
  private final RecipientDirectory recipients;
  private final InviteLinks inviteLinks;
  private final SmsOptOuts optOuts;
  private final NoticeOutbox outbox;

  public NoticeResendStateStore(
      NoticeRepository notices,
      ResponseRequestRepository requests,
      CounterpartReader counterparts,
      RecipientDirectory recipients,
      InviteLinks inviteLinks,
      SmsOptOuts optOuts,
      NoticeOutbox outbox) {
    this.notices = notices;
    this.requests = requests;
    this.counterparts = counterparts;
    this.recipients = recipients;
    this.inviteLinks = inviteLinks;
    this.optOuts = optOuts;
    this.outbox = outbox;
  }

  @Override
  public NoticeResendState load(ActionCommand command) {
    // 접근 검증이 이미 잠근 통지다(같은 트랜잭션이라 다시 잠가도 기다리지 않음)
    Notice notice = notices.findForUpdate(command.target().id()).orElseThrow();
    if (notice.isResend() || notices.findByResendOfNoticeId(notice.getId()).isPresent()) {
      return NoticeResendState.of(Block.USED);
    }
    if (!notice.isResendable()) {
      return NoticeResendState.of(Block.NOT_NOW);
    }
    ResponseRequest request = requests.findById(notice.getResponseRequestId()).orElseThrow();
    if (request.getStatus() != RequestStatus.WAITING
        || notices.existsLaterSms(request.getId(), notice.getCreatedAt(), notice.getId())
        || notices.existsViewedInApp(request.getId(), notice.getRecipientPartyId())
        || !canReceive(notice, request)) {
      return NoticeResendState.of(Block.NOT_NOW);
    }
    return NoticeResendState.of(Block.NONE);
  }

  private boolean canReceive(Notice notice, ResponseRequest request) {
    RoomParties parties = counterparts.read(notice.getRoomRecordId(), request.getRequestedBySide());
    if (!parties.canOpen(request.getKind())) {
      return false; // 지금 호실 단계에서 이 종류는 문자를 내지 않는다(재통지와 같음, RenotifyStateStore)
    }
    PartyFacts counterpart = parties.counterpart();
    if (counterpart == null || !notice.getRecipientPartyId().equals(counterpart.partyId())) {
      return false;
    }
    Recipient recipient = recipients.resolve(notice.getRecipientPartyId());
    String phone;
    if (counterpart.presence() == PartyPresence.CONNECTED
        && recipient instanceof Recipient.VerifiedMember(var memberId, var memberPhone)) {
      if (!counterpart.smsEnabled()
          || (parties.counterpartSharingStoppedApplies()
              && request.getKind() != RequestKind.END_REQUEST)) {
        return false;
      }
      phone = memberPhone;
    } else if (counterpart.presence() == PartyPresence.INVITED
        && recipient instanceof Recipient.Invitee(var inviteePhone)) {
      if (notice.getLinkId() != null && inviteLinks.isInvalidatedInvite(notice.getLinkId())) {
        return false;
      }
      phone = inviteePhone;
    } else {
      return false;
    }
    return !optOuts.isOptedOut(phone);
  }

  @Override
  public SavedState save(ActionCommand command, NoticeResendState next) {
    Notice failed = notices.findForUpdate(command.target().id()).orElseThrow();
    return SavedState.unchanged()
        .withPayload("resentNoticeId", outbox.enqueueResend(failed).toString());
  }
}
