package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RequestHandle;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.dto.SmsNoticeCommand;
import com.chilsuitjo.back.notification.dto.SoloCheck;
import com.chilsuitjo.back.notification.dto.SoloQuery;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.CloseAllScope;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestReach;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.rule.SoloReason;
import com.chilsuitjo.back.notification.rule.SoloRule;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 응답 요청을 DB({@code state.response_request})에 두는 실제 {@link WaitService}·{@link WaitQuery}. 쓰기와 조회가
 * 같은 행을 본다.
 *
 * <p><b>부르는 법.</b> 바꾸는 메서드는 원인 행동의 {@code StateStore.save} 안에서만 부른다({@code MANDATORY}). pipeline이
 * 호실 행을 먼저 잠근 트랜잭션이라 한 호실의 요청 바꾸기는 줄을 서고, 행동이 되돌아가면 요청도 함께 되돌아간다. 만든 시각·닫힌 시각은 그 행동의 시각({@link
 * ActionRequestContext#at()})이다(decisions 2026-11-19). 기다림 시작은 이 시각이 아니라 통지가 전달된 시각이다.
 *
 * <p><b>아직 하지 않는 것.</b>
 *
 * <ul>
 *   <li>통지·문자: 요청을 열어도 통지를 만들지 않는다(요청 → 통지 연결은 NOTI-1, #100). 기다림 시작({@code first_notified_at}·재통지
 *       기한)은 요청에 걸린 통지가 닿을 때 {@link NoticeWaitStart}가 적는다. 재통지는 {@link RenotifyWorker}가 내고 재통지가 닿으면
 *       미확인 기한이 생기지만, 미확인 작업자가 없어 요청은 {@code WAITING}에서 넘어가지 않는다
 *   <li>재통지가 닿은 뒤 기한 다시 세기: 고친 내용 확인·제안만 미확인 기한을 그 시각부터 72시간으로 다시 정하고(03 1-4·03 E, 미확인 뒤 다시 기다림
 *       포함), 그 밖의 종류는 저장한 기한 그대로다({@link ResponseRequest#recount})
 *   <li>{@link #closeAll}: 상대 탈퇴·거주 종료(#370 B-1)·정산 완료·공유 중단(#370 Q4)을 {@link CloseAllScope} 범위대로
 *       닫고, 그 밖의 이유는 {@code UnsupportedOperationException}이다
 *   <li>{@link #closeRequestedBy}: 초대 거절(#392)만 받아 요청한 측 하나의 열린 요청을 닫는다. 이 이유는 {@code closeAll}로
 *       넘기면 {@code IllegalArgumentException}이다(양방향으로 닫히지 않게)
 * </ul>
 */
@Service
public class JpaWaitService implements WaitService, WaitQuery {

  private static final Set<RequestStatus> OPEN =
      EnumSet.of(RequestStatus.WAITING, RequestStatus.UNCONFIRMED);

  private final ResponseRequestRepository requests;
  private final CounterpartReader counterparts;
  private final ActionRequestContext requestContext;
  private final RoomGateReader rooms;
  private final NoticeOutbox outbox;
  private final InAppResponseNotices inApp;
  private final NoticeRepository notices;
  private final InviteLinks inviteLinks;
  private final Duration renotifyAfter;
  private final Duration unconfirmedAfter;

  public JpaWaitService(
      ResponseRequestRepository requests,
      CounterpartReader counterparts,
      ActionRequestContext requestContext,
      RoomGateReader rooms,
      NoticeOutbox outbox,
      InAppResponseNotices inApp,
      NoticeRepository notices,
      InviteLinks inviteLinks,
      @Value("${app.wait.renotify:48h}") Duration renotifyAfter,
      @Value("${app.wait.unconfirmed:24h}") Duration unconfirmedAfter) {
    this.requests = requests;
    this.counterparts = counterparts;
    this.requestContext = requestContext;
    this.rooms = rooms;
    this.outbox = outbox;
    this.inApp = inApp;
    this.notices = notices;
    this.inviteLinks = inviteLinks;
    this.renotifyAfter = WaitDurations.require(renotifyAfter, "app.wait.renotify");
    this.unconfirmedAfter = WaitDurations.require(unconfirmedAfter, "app.wait.unconfirmed");
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public RequestHandle open(OpenRequestCommand command) {
    Optional<ResponseRequest> existing =
        openRequest(command.kind(), command.target(), command.requestedBySide());
    if (existing.isPresent()) {
      ResponseRequest request = existing.get();
      if (command.kind() == RequestKind.PROPOSAL
          && request.getRequestedBySide() != command.requestedBySide()) {
        // 상대 안이 기다리는 중에 낸 안은 역제안이다. 이전 요청을 닫지 않고 열면 그 요청이 남아 기다림이 끝나지 않는다
        throw new IllegalStateException(
            "상대 쪽 제안 요청이 열려 있어요. 역제안이면 먼저 answered로 닫아 주세요(05 proposal ③)");
      }
      return new RequestHandle(request.getId(), false);
    }
    RoomParties parties = counterparts.read(command.roomRecordId(), command.requestedBySide());
    if (RequestReach.receiverGone(parties)) {
      // 탈퇴한 상대는 돌아오지 않아 답할 사람이 없다(03 L). 만들면 통지도 끝도 없는 기다림이 남는다(#314). 행동은 부르는 쪽 그대로 남는다
      return RequestHandle.notOpened();
    }
    ResponseRequest created =
        requests.save(
            new ResponseRequest(
                command.roomRecordId(),
                command.kind(),
                command.target(),
                command.requestedBySide(),
                requestContext.at()));
    notifyConnectedCounterpart(command, parties, created);
    notifyInvitedCounterpart(command, parties, created);
    return new RequestHandle(created.getId(), true);
  }

  @Override
  @Transactional(readOnly = true)
  public boolean canAsk(UUID roomRecordId, RequestKind kind, PartySide requestedBySide) {
    return RequestReach.canAskNow(counterparts.read(roomRecordId, requestedBySide), kind);
  }

  /**
   * 연결된 상대에게 새 요청의 첫 통지를 넣는다(SV-04·NOTI-1, 03 1-1 "타이머 시작점", 03 K "응답 필요"). 요청과 같은 트랜잭션이라 원인 행동이
   * 되돌아가면 통지도 남지 않는다. 이미 열린 요청에 묶일 때({@code created=false})는 새 통지가 없다.
   *
   * <ul>
   *   <li>서비스 안 "응답 필요" 알림과 그 통지 줄({@link InAppResponseNotices})은 문자 설정과 상관없이 만든다
   *   <li>문자를 켰고 수신 거부가 아니면 요청 통지 {@code REQUEST} 문자를 더한다. 문자는 아웃박스 작업자가 보내고(운영 {@code disabled}면
   *       보내지 않음), 닿거나 열리거나 알림을 읽으면 {@link NoticeWaitStart}가 기다림을 시작한다
   *   <li>문자를 껐으면(03 K "그만 받기"도 설정 끔이 됨) 알림을 만든 시각부터 기다린다. 전달로 적지 않고 {@code first_notified_at}에만
   *       남는다
   *   <li>문자를 켰는데 번호가 수신 거부 목록에 있으면(예외 상태) 문자 없이 알림을 읽을 때부터 기다린다
   * </ul>
   *
   * <p>넣지 않는 경우:
   *
   * <ul>
   *   <li>상대가 연결된 회원이 아님. 초대한 자리는 {@link #notifyInvitedCounterpart}와 초대 경로({@link
   *       InviteRequestLinker})가 통지를 맡고, 번호만 있거나 없는 자리는 받을 사람이 없다
   *   <li>상대 공유 중단이 살아 있음(03 B "그만둔 사람에게는 새 확인 요청을 만들지 않는다"). 그만둔 사람도 답하는 거주 종료 요청만 보낸다
   *   <li>받는 회원이 탈퇴 중. 탈퇴가 이 요청도 닫는다
   * </ul>
   *
   * <p>고친 내용 확인도 새 요청이면 첫 통지가 간다. "그 기록에 마지막 문자를 보낸 지 7일"(03 1-4 "미확인 뒤 다시 고침")은 미확인이 된 같은 요청을 다시
   * 기다림으로 돌릴 때({@link #restart}의 {@code rewait}, {@code created=false})의 규칙이라 이 길에 오지 않는다.
   */
  private void notifyConnectedCounterpart(
      OpenRequestCommand command, RoomParties parties, ResponseRequest request) {
    PartyFacts recipient = parties.counterpart();
    if (recipient.presence() != PartyPresence.CONNECTED
        || recipient.partyId() == null
        || recipient.memberId() == null) {
      return;
    }
    if (parties.counterpartSharingStoppedApplies() && command.kind() != RequestKind.END_REQUEST) {
      return;
    }
    // 통지는 (요청, 호실) 복합 외래 키로 요청을 가리킨다. 엔티티 종류별로 삽입을 모아도 요청이 먼저 들어가게 내보낸다(InviteRequestLinker와 같음)
    requests.flush();
    Optional<Instant> shown =
        inApp.open(request, recipient.partyId(), recipient.memberId(), request.getCreatedAt());
    if (shown.isEmpty()) {
      return; // 받는 회원이 탈퇴 중이다. 탈퇴가 이 요청도 닫는다(closeAll COUNTERPART_WITHDRAWN)
    }
    if (recipient.smsEnabled() && !recipient.optedOut()) {
      outbox.enqueueSms(
          new SmsNoticeCommand(
              command.roomRecordId(),
              recipient.partyId(),
              NoticeKind.REQUEST,
              request.getId(),
              null));
      return;
    }
    if (!recipient.smsEnabled()) {
      // 문자를 끈 회원(그만 받기도 설정 끔이 된다, 03 K "회원의 문자 설정")은 알림을 만든 시각부터 센다(03 1-1 "타이머 시작점", 06
      // NOTI-3d). 전달로 적지 않고 요청의 first_notified_at에만 남는다
      request.startWaiting(shown.get(), renotifyAfter);
    }
    // 문자를 켰는데 번호가 수신 거부 목록에 있는 것은 본인이 알림을 고른 것이 아닌 예외 상태다(번호 인증이 수신 거부를 지움, decisions
    // 2026-11-16·2026-11-28). 문자는 보내지 않고, 알림을 읽을 때부터 센다(A #492 계약)
  }

  /**
   * 초대됨(연결 전) 상대에게 초대 뒤 새로 연 요청의 첫 통지를 그 기록의 링크로 넣는다(03 3장 "(자동) 초대 뒤 새 기록": 새 기록마다 그 기록의 링크로 통지,
   * 03 1-4 "연결 전 상대" ①, v0.3 QA D-1). 링크로 볼 수 있는 기록(하자 확인·종료 확인·점검 확인)만이고 돈 기록은 연결 전에 요청이 없다({@link
   * RequestReach#canAskNow}). 링크는 {@link InviteRequestLinker}의 다른 기록 통지와 같게 그 자리·그 기록으로 발급한다(같은 기록의
   * 유효한 링크가 있으면 다시 씀). 기다림은 이 통지가 닿을 때 {@link NoticeWaitStart}가 시작한다.
   *
   * <p>넣지 않는 경우:
   *
   * <ul>
   *   <li>지금 초대 링크로 간 초대 문자가 아직 없음. 초대·번호 고치기 저장 안({@link InviteRequestLinker#onInvite})에서 열린 요청이라
   *       그쪽이 초대 문자에 붙이거나 그 기록 링크로 통지를 넣는다(같은 문자가 두 통 가지 않게)
   *   <li>상대가 문자를 그만 받아 초대 번호가 빔({@code optedOut}). 보낼 번호가 없다(03 K)
   * </ul>
   *
   * <p>수신 거부 목록·하루 한도·밤 보류는 다른 문자와 같이 아웃박스 작업자가 보낼 때 본다.
   */
  private void notifyInvitedCounterpart(
      OpenRequestCommand command, RoomParties parties, ResponseRequest request) {
    PartyFacts recipient = parties.counterpart();
    if (recipient.presence() != PartyPresence.INVITED
        || recipient.partyId() == null
        || recipient.optedOut()
        || !RequestReach.canAskNow(parties, command.kind())
        || !invited(command.roomRecordId(), recipient.partyId())) {
      return;
    }
    UUID issuedBy = Objects.requireNonNull(parties.mine().memberId(), "요청한 측 회원이 없어요(초대 링크 발급자)");
    // 통지는 (요청, 호실) 복합 외래 키로 요청을 가리킨다. 요청이 먼저 들어가게 내보낸다(InviteRequestLinker와 같음)
    requests.flush();
    UUID link =
        inviteLinks.issueInvite(
            command.roomRecordId(), recipient.partyId(), command.target(), issuedBy);
    outbox.enqueueSms(
        new SmsNoticeCommand(
            command.roomRecordId(),
            recipient.partyId(),
            NoticeKind.REQUEST,
            request.getId(),
            link));
  }

  /** 이 자리에 지금 초대 링크(무효가 아닌 링크)로 간 초대 문자가 있나. 번호를 고쳐 다시 초대하는 중이면 옛 초대 문자의 링크는 모두 무효다. */
  private boolean invited(UUID roomRecordId, UUID partyId) {
    return notices.findInviteLinkIds(roomRecordId, partyId).stream()
        .anyMatch(link -> link != null && !inviteLinks.isInvalidatedInvite(link));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void answered(RequestTarget target, RequestKind kind, PartySide answeredBySide) {
    // 답한 측의 상대가 보낸 요청만 답이다. 점검 확인은 이것으로 방향을 고른다
    PartySide requestedBySide = counterpartOf(answeredBySide);
    openRequests(kind, target).stream()
        .filter(r -> r.getRequestedBySide() == requestedBySide)
        .forEach(r -> r.answer(answeredBySide));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void withdrawn(RequestTarget target, RequestKind kind, PartySide requestedBySide) {
    openRequests(kind, target).stream()
        .filter(r -> r.getRequestedBySide() == requestedBySide)
        .forEach(r -> r.withdraw(requestedBySide));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public RequestHandle restart(OpenRequestCommand command) {
    if (!canOpen(command.roomRecordId(), command.kind())) {
      throw new IllegalStateException(command.kind() + "는 지금 호실 단계에서 열 수 없어요. canOpen으로 먼저 막아 주세요");
    }
    Optional<ResponseRequest> existing =
        openRequest(command.kind(), command.target(), command.requestedBySide());
    if (existing.isEmpty()) {
      // 요청이 없거나 닫혔으면(답함·닫힘·거둠) 되살리지 않고 새로 연다(03 1-4 "닫힌 요청을 자동으로 되살리지 않는다")
      return open(command);
    }
    ResponseRequest request = existing.get();
    if (command.kind() == RequestKind.PROPOSAL) {
      if (request.getRequestedBySide() != command.requestedBySide()) {
        throw new IllegalStateException(
            "상대 쪽 제안 요청이 열려 있어요. 역제안이면 answered 다음 open을 불러 주세요(05 proposal ③)");
      }
      request.rewait(requestContext.at(), renotifyAfter, unconfirmedAfter);
    } else if (command.kind() == RequestKind.CORRECTION_CONFIRM
        && request.getStatus() == RequestStatus.UNCONFIRMED) {
      // 미확인 뒤 같은 기록을 또 고치면 새 요청을 열지 않고 같은 요청이 다시 기다림이 된다(03 1-4 "미확인 뒤 다시 고침", #104)
      request.rewait(requestContext.at(), renotifyAfter, unconfirmedAfter);
    } else if (!SoloRule.opensSolo(command.kind())
        && request.getStatus() == RequestStatus.WAITING) {
      // 고친 내용 확인 등은 마지막으로 더한 시각부터 다시 센다(03 1-4 "기한"). 혼자 진행이 열리는 종류는 기한이 보낸 뒤 고정이라 묶기만
      // 한다(미확인이어도 상태·기한 그대로)
      request.recount(requestContext.at(), renotifyAfter, unconfirmedAfter);
    }
    return new RequestHandle(request.getId(), false);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void close(RequestTarget target, RequestKind kind, ClosedReason reason) {
    // 점검 확인은 두 방향이 같은 대상·종류라 둘 다 닫는다(WaitService#close)
    List<ResponseRequest> open = openRequests(kind, target);
    if (!open.isEmpty()) {
      var at = requestContext.at();
      open.forEach(r -> r.close(reason, at));
    }
  }

  /**
   * 정해진 범위({@link CloseAllScope}: 상대 탈퇴, 거주 종료, 정산 완료, 공유 중단)만 닫는다. 그 밖의 이유는 정하기 전이라 {@code
   * UnsupportedOperationException}이다(조용히 0을 돌려주면 닫히지 않은 요청이 남음). 닫힌 시각은 행동 시각이고, 부르는 쪽이 호실을 잠근
   * {@code save} 안에서 부른다.
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public int closeAll(UUID roomRecordId, ClosedReason reason, Set<RequestKind> kinds) {
    return closeAll(roomRecordId, reason, kinds, requestContext::at);
  }

  /** 탈퇴처럼 pipeline 밖의 서버 업무가 자기 트랜잭션에서 업무 시각으로 부른다({@link WaitService}). 호실 잠금을 다시 확인한다. */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public int closeAll(UUID roomRecordId, ClosedReason reason, Set<RequestKind> kinds, Instant at) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Instant closedAt = Objects.requireNonNull(at, "at").truncatedTo(ChronoUnit.MICROS);
    rooms.lockAndRead(roomRecordId, Actor.server());
    return closeAll(roomRecordId, reason, kinds, () -> closedAt);
  }

  /**
   * 초대 거절처럼 한 방향만 닫는다({@link WaitService#closeRequestedBy}). 행동 시각은 pipeline {@code save}의 시각이다.
   */
  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public int closeRequestedBy(UUID roomRecordId, PartySide requestedBySide, ClosedReason reason) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(requestedBySide, "requestedBySide");
    Objects.requireNonNull(reason, "reason");
    if (!CloseAllScope.oneWay(reason)) {
      throw new IllegalArgumentException("한 방향으로 닫는 이유가 아니에요: " + reason);
    }
    return close(
        roomRecordId,
        reason,
        EnumSet.allOf(RequestKind.class),
        requestedBySide,
        requestContext::at);
  }

  private int closeAll(
      UUID roomRecordId, ClosedReason reason, Set<RequestKind> kinds, Supplier<Instant> at) {
    if (CloseAllScope.oneWay(reason)) {
      // 방향 없이 닫으면 거절한 측이 요청한 것까지 닫힌다
      throw new IllegalArgumentException(reason + "는 closeRequestedBy로 한 방향만 닫아요");
    }
    return close(roomRecordId, reason, kinds, null, at);
  }

  /** {@code requestedBySide}가 null이면 양방향. */
  private int close(
      UUID roomRecordId,
      ClosedReason reason,
      Set<RequestKind> kinds,
      PartySide requestedBySide,
      Supplier<Instant> at) {
    Map<RequestKind, Set<RequestStatus>> targets = CloseAllScope.targets(reason, kinds);
    Set<RequestStatus> anyStatus = EnumSet.noneOf(RequestStatus.class);
    targets.values().forEach(anyStatus::addAll);
    List<ResponseRequest> open =
        requests.findInRoom(roomRecordId, targets.keySet(), anyStatus).stream()
            .filter(r -> targets.get(r.getKind()).contains(r.getStatus()))
            .filter(r -> requestedBySide == null || r.getRequestedBySide() == requestedBySide)
            .toList();
    if (!open.isEmpty()) {
      Instant closedAt = at.get(); // 3인자는 닫을 것이 있을 때만 행동 시각을 읽는다(전과 같음)
      open.forEach(r -> r.close(reason, closedAt));
    }
    return open.size();
  }

  @Override
  @Transactional(readOnly = true)
  public boolean canOpen(UUID roomRecordId, RequestKind kind) {
    // 호실 단계는 측과 상관없다. read의 측은 판단에 쓰지 않는다
    return counterparts.read(roomRecordId, PartySide.TENANT).canOpen(kind);
  }

  @Override
  @Transactional(readOnly = true)
  public SoloCheck canGoSolo(SoloQuery query) {
    Optional<ResponseRequest> request =
        openRequest(query.kind(), query.target(), query.requestedBySide())
            .filter(r -> r.getRequestedBySide() == query.requestedBySide());
    if (request.isEmpty()) {
      return SoloCheck.notYet(null);
    }
    ResponseRequest r = request.get();
    if (r.getStatus() == RequestStatus.UNCONFIRMED) {
      SoloReason reason = r.getSoloReason() != null ? r.getSoloReason() : SoloReason.UNCONFIRMED;
      return r.getUnconfirmedDueAt() != null
          ? SoloCheck.allowedSince(reason, r.getUnconfirmedDueAt())
          : SoloCheck.allowedBecause(reason);
    }
    if (r.getStatus() == RequestStatus.WAITING) {
      // 상대가 문자를 그만 받아 번호를 비웠으면 다시 초대하기 전에는 닿을 길이 없어 수신 거부다(03 1-1 ②, #83 (가)). 요청 상태는 기다림 그대로다
      SoloCheck optedOut =
          SoloRule.optedOut(
              counterparts.read(query.roomRecordId(), query.requestedBySide()), r.getKind());
      if (optedOut.allowed()) {
        return optedOut;
      }
      // 다시 보낸 문자도 최종 실패했으면 문자가 가지 않음(03 1-1 ⑤, NOTI-6a). 요청 상태는 기다림 그대로다(미확인으로 표시하지 않음)
      Optional<Notice> last = notices.findLastSms(r.getId());
      SoloCheck undelivered =
          SoloRule.undelivered(
              r.getKind(),
              r.isWaitStarted(),
              last.map(Notice::isResend).orElse(false),
              last.filter(n -> n.getStatus() == NoticeStatus.FAILED)
                  .map(Notice::getFailedAt)
                  .orElse(null),
              last.map(Notice::getFailureCause).orElse(null));
      if (undelivered.allowed()) {
        return undelivered;
      }
    }
    return SoloCheck.notYet(r.getUnconfirmedDueAt());
  }

  @Override
  @Transactional(readOnly = true)
  public SoloCheck canGoSoloDirectly(SoloQuery query) {
    return SoloRule.direct(
        counterparts.read(query.roomRecordId(), query.requestedBySide()), query.kind());
  }

  @Override
  @Transactional(readOnly = true)
  public List<RequestView> awaiting(UUID roomRecordId, PartySide answeringSide) {
    return requests.findOpenRequestedBy(roomRecordId, counterpartOf(answeringSide)).stream()
        .map(JpaWaitService::view)
        .toList();
  }

  /** 호실 수와 상관없이 한 번 읽고 호실마다 요청한 측으로 나눈다(#679). 호실 안 순서는 {@link #awaiting}과 같은 만든 순서다. */
  @Override
  @Transactional(readOnly = true)
  public Map<UUID, List<RequestView>> awaitingIn(Map<UUID, PartySide> answeringSides) {
    Map<UUID, List<RequestView>> result = new HashMap<>();
    answeringSides.keySet().forEach(room -> result.put(room, new ArrayList<>()));
    for (ResponseRequest r : requests.findOpenIn(answeringSides.keySet())) {
      PartySide answering = answeringSides.get(r.getRoomRecordId());
      if (answering != null && r.getRequestedBySide() == counterpartOf(answering)) {
        result.get(r.getRoomRecordId()).add(view(r));
      }
    }
    return result;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<RequestView> latest(RequestKind kind, RequestTarget target) {
    if (kind == RequestKind.INSPECTION_CONFIRM) {
      throw new IllegalArgumentException(kind + "는 방향이 둘이라 latest로 읽지 않아요");
    }
    return requests.findLatest(kind, target).map(JpaWaitService::view);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<RequestView> latestInspectionConfirm(
      UUID inspectionId, PartySide requestedBySide) {
    return requests
        .findLatestInspectionConfirm(inspectionId, requestedBySide)
        .map(JpaWaitService::view);
  }

  @Override
  @Transactional(readOnly = true)
  public int closedByRoomEnd(UUID roomRecordId, PartySide requestedBySide) {
    return Math.toIntExact(
        requests.countByRoomRecordIdAndClosedReasonAndRequestedBySideAndKindIn(
            roomRecordId, ClosedReason.ROOM_ENDED, requestedBySide, ROOM_ENDED_NOTICE_KINDS));
  }

  /** 대상·종류의 열린 요청. 점검 확인은 두 방향이 있을 수 있다. */
  private List<ResponseRequest> openRequests(RequestKind kind, RequestTarget target) {
    return requests.findByStatusIn(kind, target, OPEN);
  }

  /**
   * 새로 열지 묶을지 정할 때 보는 열린 요청 하나. 점검 확인은 요청한 측까지 보고, 그 밖은 대상·종류로 하나다(V1 유니크, 미확인도 열린 요청으로 봄). 둘 이상이면
   * 제약이 깨진 것이라 조용히 고르지 않는다.
   */
  private Optional<ResponseRequest> openRequest(
      RequestKind kind, RequestTarget target, PartySide requestedBySide) {
    List<ResponseRequest> open = openRequests(kind, target);
    if (kind == RequestKind.INSPECTION_CONFIRM) {
      open = open.stream().filter(r -> r.getRequestedBySide() == requestedBySide).toList();
    }
    if (open.size() > 1) {
      throw new IllegalStateException(kind + " 열린 요청이 " + open.size() + "건이에요");
    }
    return open.stream().findFirst();
  }

  static RequestView view(ResponseRequest r) {
    return new RequestView(
        r.getId(),
        r.getKind(),
        r.target(),
        r.getRequestedBySide(),
        r.getStatus(),
        r.getCreatedAt(),
        r.getFirstNotifiedAt(),
        r.getUnconfirmedDueAt(),
        r.getSoloReason(),
        r.getClosedReason(),
        r.getClosedAt());
  }

  // global/common의 PartySide에 메서드를 더하면 모든 도메인의 공통 계약이 바뀌어 여기에만 둔다
  private static PartySide counterpartOf(PartySide side) {
    return side == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
  }
}
