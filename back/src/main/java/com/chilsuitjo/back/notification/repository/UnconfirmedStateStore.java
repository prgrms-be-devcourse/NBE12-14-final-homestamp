package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.StateStore;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RequestUnconfirmed;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.dto.UnconfirmedPayload;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestReach;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.rule.SoloReason;
import com.chilsuitjo.back.notification.rule.UnconfirmedPlan;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 미확인 처리 행동({@code MARK_UNCONFIRMED}, 서버, K-11)의 상태 저장. 부르는 곳은 {@code UnconfirmedWorker}뿐이다.
 *
 * <p><b>잠근 뒤 확인({@link #check})</b>. 호실을 잠근 뒤 부른다. 하나라도 맞지 않으면 {@link UnconfirmedSkipped}이고 아무것도 쓰지
 * 않는다(요청은 기다림 그대로):
 *
 * <ul>
 *   <li>켠 종류다(1차는 하자 확인·종료 확인, #370 K-11 표. 점검 확인 #460·거주 종료 요청 A-10도 켤 수 있다). 꺼진 종류는 기한이 지나도 기다림으로
 *       남고 켜면 지난 기한부터 처리된다
 *   <li>요청이 지금도 기다림이고 기다림이 시작됐고, 미확인 기한이 후보를 읽을 때와 같고(같은 기회, 키에 넣은 값) 지났다. 미확인 기한은 재통지가 닿아야 생긴다(03
 *       1-1: 받지 못한 사람은 미확인이 되지 않음)
 *   <li>지금 호실 단계에서 그 종류를 열 수 있고 합류 전 기록이 아니다(재통지와 같은 문)
 *   <li>답할 자리가 연결 전이나 연결됨이고 어느 쪽도 공유 중단 제한이 없다(그만둔 사람도 답하는 거주 종료 요청은 예외, {@link
 *       RequestReach#blockedBySharingStop}). 거절·탈퇴·공유 중단 뒤 요청 정리는 각 결정이 하고 여기서 미확인으로 만들지 않는다
 * </ul>
 *
 * <p><b>저장</b>: 요청을 미확인으로 바꾸고(혼자 진행 이유는 연결됨이면 {@code UNCONFIRMED}, 연결 전이면 {@code NOT_CONNECTED}, 03
 * 1-4), 요청한 측 회원에게 미확인 알림을 넣고, 같은 트랜잭션의 동기 이벤트 {@link RequestUnconfirmed}를 낸다(#370 A-10). 하나라도 실패하면
 * 모두 되돌아간다.
 */
@Component
public class UnconfirmedStateStore implements StateStore<UnconfirmedPlan> {

  private static final Set<PartyPresence> CAN_ANSWER =
      EnumSet.of(PartyPresence.INVITED, PartyPresence.CONNECTED);

  private final ResponseRequestRepository requests;
  private final CounterpartReader counterparts;
  private final RoomGateReader rooms;
  private final InAppNotifier notifier;
  private final ApplicationEventPublisher events;
  private final ActionRequestContext requestContext;
  private final Clock clock;
  private final Set<RequestKind> enabledKinds;

  public UnconfirmedStateStore(
      ResponseRequestRepository requests,
      CounterpartReader counterparts,
      RoomGateReader rooms,
      InAppNotifier notifier,
      ApplicationEventPublisher events,
      ActionRequestContext requestContext,
      Clock clock,
      @Value("${app.wait.unconfirmed-worker.kinds:DEFECT_CONFIRM,CLOSE_CONFIRM,END_REQUEST}")
          List<RequestKind> enabledKinds) {
    this.requests = requests;
    this.counterparts = counterparts;
    this.rooms = rooms;
    this.notifier = notifier;
    this.events = events;
    this.requestContext = requestContext;
    this.clock = clock;
    this.enabledKinds =
        enabledKinds.isEmpty() ? EnumSet.noneOf(RequestKind.class) : EnumSet.copyOf(enabledKinds);
    if (!FIRST_KINDS.containsAll(this.enabledKinds)) {
      // 도메인 후속(화면·리스너)이 붙기 전에 켜면 요청만 "확인 없음"이 되고 상태가 따라오지 않는다(#370 K-11)
      throw new IllegalStateException(
          "app.wait.unconfirmed-worker.kinds는 지금 하자 확인·종료 확인·점검 확인·거주 종료 요청만 켤 수 있어요: "
              + this.enabledKinds);
    }
  }

  /**
   * 지금 켤 수 있는 종류(#370 K-11 1차 + 점검 확인 #460 + 거주 종료 요청 A-10). 점검 확인은 inspection 리스너({@code
   * InspectionUnconfirmedListener})가 항목 표시와 자동 잠금을, 거주 종료 요청은 room 리스너({@code
   * RoomEndUnconfirmedListener})가 거주 종료 적용을 맡는다. 기본값({@code app.wait.unconfirmed-worker.kinds})에는
   * 하자 확인·종료 확인에 거주 종료 요청을 더했다(v0.3 통합 QA N7 길3, A-10 (4) 조건 확인 뒤). 점검 확인은 넣지 않았다. 다른 종류는 화면·도메인
   * 후속이 생긴 뒤 하나씩 더한다.
   */
  public static final Set<RequestKind> FIRST_KINDS =
      Collections.unmodifiableSet(
          EnumSet.of(
              RequestKind.DEFECT_CONFIRM,
              RequestKind.CLOSE_CONFIRM,
              RequestKind.INSPECTION_CONFIRM,
              RequestKind.END_REQUEST));

  /** 켠 종류(후보 조회에 씀). */
  public Set<RequestKind> enabledKinds() {
    return Collections.unmodifiableSet(enabledKinds);
  }

  /**
   * 호실을 잠근 뒤 이 요청을 지금 미확인으로 만들 수 있는지 보고 처리를 돌려준다. 읽기만 한다.
   *
   * @param dueAt 후보를 읽을 때의 미확인 기한(키에 넣은 값)
   * @throws UnconfirmedSkipped 지금 할 수 없음(위 목록)
   */
  public UnconfirmedPlan check(UUID roomRecordId, UUID requestId, Instant dueAt) {
    Instant now = clock.instant(); // 요청 시각은 save 안에서만 읽힌다. 잠근 뒤 확인은 지금 시계로 본다(재통지와 같음)
    ResponseRequest request =
        requests.findById(requestId).orElseThrow(() -> new UnconfirmedSkipped("없음"));
    if (!enabledKinds.contains(request.getKind())) {
      throw new UnconfirmedSkipped("켜지 않은 종류");
    }
    if (request.getStatus() != RequestStatus.WAITING
        || !request.isWaitStarted()
        || request.getUnconfirmedDueAt() == null
        || !request.getUnconfirmedDueAt().equals(dueAt)
        || request.getUnconfirmedDueAt().isAfter(now)) {
      throw new UnconfirmedSkipped("기다림 아님 또는 다른 기회·기한 전");
    }
    RoomParties parties = counterparts.read(roomRecordId, request.getRequestedBySide());
    if (!parties.canOpen(request.getKind())) {
      throw new UnconfirmedSkipped("지금 호실 단계에서 이 종류는 진행하지 않음");
    }
    if (rooms.read(roomRecordId, Actor.server()).joinedAway()) {
      throw new UnconfirmedSkipped("합류 전 기록");
    }
    PartyFacts answering = parties.counterpart();
    if (answering.partyId() == null
        || !CAN_ANSWER.contains(answering.presence())
        || RequestReach.blockedBySharingStop(parties, request.getKind())) {
      throw new UnconfirmedSkipped("답할 자리가 답할 수 없음");
    }
    SoloReason reason =
        answering.presence() == PartyPresence.CONNECTED
            ? SoloReason.UNCONFIRMED
            : SoloReason.NOT_CONNECTED;
    return new UnconfirmedPlan(roomRecordId, requestId, dueAt, reason, parties.mine().memberId());
  }

  /** 작업자의 접근 검증과 같은 잠금·트랜잭션 안이라 그 사이 요청이 바뀌지 않는다. 지금 기한으로 다시 본다(같은 기회인지는 접근 검증이 후보의 기한으로 이미 봤다). */
  @Override
  public UnconfirmedPlan load(ActionCommand command) {
    // 행동 대상은 요청이 가리키는 기록일 수 있어 요청은 payload로 읽는다(decisions 2026-11-28)
    Object raw = command.payload().get(UnconfirmedPayload.RESPONSE_REQUEST_ID);
    if (raw == null) {
      throw new IllegalArgumentException("payload에 응답 요청 ID가 없어요");
    }
    UUID requestId = UUID.fromString(raw.toString());
    Instant due =
        requests
            .findById(requestId)
            .map(ResponseRequest::getUnconfirmedDueAt)
            .orElseThrow(() -> new UnconfirmedSkipped("없음"));
    return check(command.roomRecordId(), requestId, due);
  }

  @Override
  public SavedState save(ActionCommand command, UnconfirmedPlan next) {
    Objects.requireNonNull(next, "next");
    ResponseRequest request =
        requests
            .findById(next.requestId())
            .orElseThrow(() -> new IllegalStateException("미확인으로 만들 응답 요청이 없어요"));
    request.markUnconfirmed(next.reason(), requestContext.at());
    if (next.requesterMemberId() != null) {
      // 탈퇴했거나 탈퇴 중인 회원에게는 만들지 않는다(JpaInAppNotifier). 미확인 전환은 그대로 한다
      notifier.notify(
          new InfoCommand(
              next.requesterMemberId(),
              next.roomRecordId(),
              InAppTopic.REQUEST_UNCONFIRMED,
              request.target(),
              request.getId()));
    }
    events.publishEvent(
        new RequestUnconfirmed(
            request.getId(),
            request.getRoomRecordId(),
            request.getKind(),
            request.target(),
            request.getRequestedBySide()));
    return SavedState.unchanged();
  }

  /** 잠근 뒤 확인에서 처리 대상이 아니다. 아무것도 쓰지 않았다(스택 없이 가볍게 만든다). */
  public static final class UnconfirmedSkipped extends RuntimeException {
    private final String reason;

    UnconfirmedSkipped(String reason) {
      super(reason, null, false, false);
      this.reason = reason;
    }

    public String reason() {
      return reason;
    }
  }
}
