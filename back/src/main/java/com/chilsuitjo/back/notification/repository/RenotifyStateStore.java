package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RenotifyPlan;
import com.chilsuitjo.back.notification.rule.RequestReach;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppResponseNotices;
import com.chilsuitjo.back.notification.service.InviteLinks;
import com.chilsuitjo.back.notification.service.NoticeOutbox;
import com.chilsuitjo.back.notification.service.NoticeWaitStart;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 재통지 행동({@code RENOTIFY}, 서버)의 상태 저장. 연결 전 자리에는 재통지 문자({@code notice} {@code RENOTIFY})를 아웃박스에
 * 넣는다. 연결 회원에게는 서비스 안 알림(통지 {@code IN_APP} + 응답 필요 알림)을 늘 넣고 문자는 설정에 따라 같이 넣는다(SV-25, {@code
 * connectedPlan}). 재통지 기한은 바꾸지 않는다. 문자를 끈 회원은 알림을 만든 시각이 재통지 도달이라 같은 트랜잭션에서 미확인 기한이 생긴다. 부르는 곳은
 * {@code RenotifyWorker}뿐이다.
 *
 * <p><b>잠근 뒤 확인({@link #check})</b>. 호실을 잠근 뒤 부른다(작업자의 접근 검증과 {@link #load}). 하나라도 맞지 않으면 {@link
 * RenotifySkipped}이고 아무것도 쓰지 않는다:
 *
 * <ul>
 *   <li>요청이 지금도 기다림이고, 기다림이 시작됐고(첫 전달 증거가 있어야 기한이 생김), 저장된 재통지 기한이 지났고, 지금 응답 기회에 재통지가 아직 없다(03 1-4
 *       "재통지 문자는 응답 기회당 한 번", 상태 무관. 링크가 번호 고치기로 무효인 재통지는 옛 기회, #370 T-2)
 *   <li>지금 호실 단계에서 그 종류를 열 수 있다({@code RoomParties.canOpen}: 정산 완료면 없음, 거주 종료 뒤면 정산을 마무리하는 종류만, 03
 *       K "거주 종료 뒤"). 합류 전 기록이 아니다
 *   <li>답할 자리가 연결 전이나 연결됨이고, 어느 쪽도 공유 중단 제한이 없다. 거절·탈퇴·공유 중단 때 요청을 어떻게 정리할지는 각 결정을 따르고 여기서 문자를 내지
 *       않는다
 *   <li>연결 회원이면 그 자리에 이 요청의 요청·초대 통지가 채널 무관하게 있다(취소·최종 실패 빼고). 아래 줄은 연결 전 자리만이다
 *   <li>그 자리에 이미 닿은 요청 통지(요청 통지·요청이 걸린 초대 문자, 전달됨·열람)가 있고 그 링크가 지금도 유효하다(링크가 없는 통지면 그대로). 재통지는 그
 *       자리·그 링크로 간다(가장 최근에 만든 것). 무효가 된 링크로는 보내지 않는다: 번호를 고쳐 무효가 된 옛 링크는 옛 번호의 문자이고(#370 T-2, 새 링크
 *       통지와 기한 다시 세기는 번호 고치기 처리가 함), 다른 이유로 무효가 된 링크는 받는 사람이 열 수 없다
 * </ul>
 *
 * <p>보낼 때의 확인(수신 거부, 받는 번호, 발송 꺼짐, 보내기 직전 링크 무효)은 문자 작업자가 다른 통지와 똑같이 한다.
 */
@Component
public class RenotifyStateStore implements StateStore<RenotifyPlan> {

  /** 재통지의 자리·링크를 정할 통지: 요청에 걸려 이미 닿은 요청 통지. 작업자의 후보 조회도 같은 종류로 새 기회를 가린다. */
  public static final Set<NoticeKind> EVIDENCE_KINDS =
      Collections.unmodifiableSet(EnumSet.of(NoticeKind.REQUEST, NoticeKind.INVITE));

  private static final Set<NoticeStatus> REACHED =
      EnumSet.of(NoticeStatus.DELIVERED, NoticeStatus.VIEWED);

  private static final Set<NoticeStatus> NOTIFIED =
      EnumSet.complementOf(EnumSet.of(NoticeStatus.CANCELLED, NoticeStatus.FAILED));
  private static final Set<PartyPresence> CAN_ANSWER =
      EnumSet.of(PartyPresence.INVITED, PartyPresence.CONNECTED);

  private final ResponseRequestRepository requests;
  private final NoticeRepository notices;
  private final CounterpartReader counterparts;
  private final RoomGateReader rooms;
  private final InviteLinks inviteLinks;
  private final NoticeOutbox outbox;
  private final InAppResponseNotices responses;
  private final NoticeWaitStart waitStart;
  private final ActionRequestContext requestContext;
  private final Clock clock;

  public RenotifyStateStore(
      ResponseRequestRepository requests,
      NoticeRepository notices,
      CounterpartReader counterparts,
      RoomGateReader rooms,
      InviteLinks inviteLinks,
      NoticeOutbox outbox,
      InAppResponseNotices responses,
      NoticeWaitStart waitStart,
      ActionRequestContext requestContext,
      Clock clock) {
    this.requests = requests;
    this.notices = notices;
    this.counterparts = counterparts;
    this.rooms = rooms;
    this.inviteLinks = inviteLinks;
    this.outbox = outbox;
    this.responses = responses;
    this.waitStart = waitStart;
    this.requestContext = requestContext;
    this.clock = clock;
  }

  /**
   * 호실을 잠근 뒤 이 요청에 지금 재통지를 낼 수 있는지 보고, 낼 재통지를 돌려준다. 읽기만 한다.
   *
   * @throws RenotifySkipped 지금 낼 수 없음(위 목록)
   */
  public RenotifyPlan check(UUID roomRecordId, UUID requestId) {
    ResponseRequest request =
        requests.findById(requestId).orElseThrow(() -> new RenotifySkipped("없음"));
    if (request.getStatus() != RequestStatus.WAITING
        || !request.isWaitStarted()
        || request.getRenotifyDueAt() == null
        || request.getRenotifyDueAt().isAfter(clock.instant())) {
      throw new RenotifySkipped("기다림 아님 또는 기한 전");
    }
    if (hasCurrentRenotify(requestId)) {
      throw new RenotifySkipped("이미 재통지함");
    }
    RoomParties parties = counterparts.read(roomRecordId, request.getRequestedBySide());
    if (!parties.canOpen(request.getKind())) {
      throw new RenotifySkipped("지금 호실 단계에서 이 종류는 문자를 내지 않음");
    }
    if (rooms.read(roomRecordId, Actor.server()).joinedAway()) {
      throw new RenotifySkipped("합류 전 기록");
    }
    PartyFacts answering = parties.counterpart();
    if (answering.partyId() == null
        || !CAN_ANSWER.contains(answering.presence())
        || RequestReach.blockedBySharingStop(parties, request.getKind())) {
      throw new RenotifySkipped("답할 자리가 답할 수 없음");
    }
    if (answering.presence() == PartyPresence.CONNECTED && answering.memberId() != null) {
      return connectedPlan(roomRecordId, requestId, answering);
    }
    Optional<Notice> evidence =
        notices.findByRequest(requestId, EVIDENCE_KINDS, NoticeChannel.SMS, REACHED).stream()
            .filter(n -> answering.partyId().equals(n.getRecipientPartyId()))
            .filter(n -> n.getLinkId() == null || !inviteLinks.isInvalidatedInvite(n.getLinkId()))
            .findFirst();
    if (evidence.isEmpty()) {
      throw new RenotifySkipped("그 자리에 닿은 통지의 링크가 지금 유효하지 않음");
    }
    return RenotifyPlan.invited(
        roomRecordId, requestId, answering.partyId(), evidence.get().getLinkId());
  }

  /**
   * 연결 회원에게 낼 재통지(SV-25, 03 1-1 "재통지도 서비스 안 알림으로"). 서비스 안 알림은 늘 가고, 문자는 잠근 뒤 읽은 지금 설정으로 정한다: 문자를 켰고
   * 번호가 수신 거부 목록에 없으면 문자도 같이 가고(먼저 닿은 쪽이 미확인 기한의 시작), 문자를 껐으면 알림을 만든 시각을 닿은 시각으로 본다. 문자를 켰는데 수신 거부
   * 목록에 있으면(예외 상태, #492) 문자 없이 알림을 읽을 때부터다. 링크는 담지 않는다(회원은 서비스에서 연다, 첫 통지와 같음).
   *
   * <p>그 자리에 이 요청의 요청·초대 통지가 하나는 있어야 한다(채널 무관, 취소·최종 실패 빼고). 기다림이 시작된 것({@code isWaitStarted})이 이미
   * 닿은 증거이고, 이 확인은 다른 자리(예: 거절 뒤 다시 초대된 새 자리)에 간 통지로 재통지하지 않게 막는다.
   */
  private RenotifyPlan connectedPlan(UUID roomRecordId, UUID requestId, PartyFacts answering) {
    boolean notified =
        notices.findByRequest(requestId, EVIDENCE_KINDS, NoticeChannel.SMS, NOTIFIED).stream()
                .anyMatch(n -> answering.partyId().equals(n.getRecipientPartyId()))
            || notices
                .findByRequest(requestId, EVIDENCE_KINDS, NoticeChannel.IN_APP, NOTIFIED)
                .stream()
                .anyMatch(n -> answering.partyId().equals(n.getRecipientPartyId()));
    if (!notified) {
      throw new RenotifySkipped("그 자리에 간 요청 통지가 없음");
    }
    boolean sms = answering.smsEnabled() && !answering.optedOut();
    return new RenotifyPlan(
        roomRecordId,
        requestId,
        answering.partyId(),
        null,
        answering.memberId(),
        sms,
        !answering.smsEnabled());
  }

  /**
   * 지금 응답 기회에 재통지가 있나(상태 무관, 취소된 것도 셈). 재통지는 응답 기회(요청 + 그 링크)마다 한 번이다(03 1-4 "기한"). 링크가 번호 고치기로
   * 무효({@code REINVITED})인 재통지는 고치기 전 번호의 기회라 세지 않는다(#370 T-2). 다른 이유의 무효(연결·거주 종료·공유 중단 등)는 초대 단계가
   * 끝난 것이라 그대로 센다. 링크가 없는 재통지도 센다. 시각을 비교하지 않으므로 같은 시각에 만든 통지에도 흔들리지 않는다.
   */
  private boolean hasCurrentRenotify(UUID requestId) {
    return notices.findLinkIdsByRequestAndKind(requestId, NoticeKind.RENOTIFY).stream()
        .anyMatch(link -> link == null || !inviteLinks.isReinvited(link));
  }

  /**
   * 재통지 행동 키에 넣을 링크: 이 요청의 가장 최근 요청·초대 통지의 링크(상태 무관, 없으면 {@code null}). 잠그기 전에 notification 표만 읽는다.
   * 번호를 고치면 새 링크의 통지가 생겨 바뀐다({@link RenotifyKey}). 잠근 뒤 실제로 고른 링크와 드물게 다를 수 있으나(그 사이 번호 고치기와 새 전달까지
   * 끝난 경우) 한 기회에 한 번은 잠근 뒤 확인이 지킨다.
   *
   * <p>"가장 최근"은 서버가 통지를 만든 시각 순서다. 새 기회의 통지는 옛 기회의 요청·초대 통지보다 적어도 사람 행동 하나(처음 초대 → 번호 고치기) 뒤에
   * 만들어지므로 같은 서버 시계에서 뒤집히지 않는다. 링크 무효 여부는 잠그기 전이라 보지 않는다({@code InviteLinks}는 잠근 뒤에만 부름). 뒤집히면 키가 옛
   * 기회의 키와 같아져 그 재통지는 재생으로 끝나므로, 인스턴스를 늘릴 때 후보 조회와 함께 다시 본다(decisions 2026-11-29 T-2).
   */
  public UUID keyLink(UUID requestId) {
    return notices
        .findByRequest(
            requestId, EVIDENCE_KINDS, NoticeChannel.SMS, EnumSet.allOf(NoticeStatus.class))
        .stream()
        .findFirst()
        .map(Notice::getLinkId)
        .orElse(null);
  }

  @Override
  public RenotifyPlan load(ActionCommand command) {
    return check(command.roomRecordId(), Objects.requireNonNull(command.target(), "target").id());
  }

  @Override
  public SavedState save(ActionCommand command, RenotifyPlan next) {
    Objects.requireNonNull(next, "next");
    if (next.connected()) {
      ResponseRequest request =
          requests
              .findById(next.requestId())
              .orElseThrow(() -> new IllegalStateException("재통지할 응답 요청이 없어요"));
      Instant now = requestContext.at(); // 행동 기록 시각과 같게(마이크로초)
      // 받는 회원이 그사이 탈퇴를 시작했으면 아무것도 남기지 않는다(행동 기록까지 되돌린다, #424)
      Notice inApp =
          responses
              .notify(
                  request,
                  NoticeKind.RENOTIFY,
                  next.recipientPartyId(),
                  next.recipientMemberId(),
                  now)
              .orElseThrow(() -> new RenotifySkipped("받는 회원이 탈퇴 중"));
      if (next.reachedOnCreate()) {
        waitStart.reached(inApp, now);
      }
    }
    if (next.sms()) {
      outbox.enqueueSms(
          new SmsNoticeCommand(
              next.roomRecordId(),
              next.recipientPartyId(),
              NoticeKind.RENOTIFY,
              next.requestId(),
              next.linkId()));
    }
    return SavedState.unchanged();
  }

  /** 잠근 뒤 확인에서 재통지 대상이 아니다. 아무것도 쓰지 않았다(스택 없이 가볍게 만든다). */
  public static final class RenotifySkipped extends RuntimeException {

    private final String reason;

    RenotifySkipped(String reason) {
      super(reason, null, false, false);
      this.reason = reason;
    }

    public String reason() {
      return reason;
    }
  }
}
