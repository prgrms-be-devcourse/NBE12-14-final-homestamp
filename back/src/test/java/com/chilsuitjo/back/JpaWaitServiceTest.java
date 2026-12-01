package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.global.common.ClosedReason;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
import com.chilsuitjo.back.notification.dto.RequestHandle;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.dto.SoloCheck;
import com.chilsuitjo.back.notification.dto.SoloQuery;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.CloseAllScope;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.rule.SoloReason;
import com.chilsuitjo.back.notification.service.JpaWaitService;
import com.chilsuitjo.back.notification.service.WaitService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 실제 DB 응답 요청({@link JpaWaitService})이 {@link WaitService} Javadoc·decisions 2026-11-19·11-26 계약대로
 * PostgreSQL에 요청을 남기고 바꾸는지 본다. 바꾸는 메서드는 {@code save} 안처럼 행동 시각 창구를 연 채 부른다. 조회는 쓰기와 같은 행을 읽는다.
 */
class JpaWaitServiceTest extends SchemaTestSupport {

  private static final Instant AT = Instant.parse("2026-11-26T03:00:00.123456Z");
  private static final Instant LATER = Instant.parse("2026-11-26T04:00:00.654321Z");

  @Autowired private JpaWaitService waits;
  @Autowired private ActionRequestContext requestContext;
  @Autowired private ResponseRequestRepository requests;
  @PersistenceContext private EntityManager entityManager;

  @Test
  void 열면_요청이_기다림으로_남고_만든_시각은_행동_시각이다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);

    RequestHandle handle =
        at(
            AT,
            () -> waits.open(command(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT)));

    assertThat(handle.created()).isTrue();
    Map<String, Object> row = row(handle.requestId());
    assertThat(row).containsEntry("status", "WAITING").containsEntry("first_notified_at", null);
    assertThat(row.get("unconfirmed_due_at")).isNull();
    assertThat(waits.latest(RequestKind.DEFECT_CONFIRM, repair))
        .map(RequestView::openedAt)
        .contains(AT);
  }

  @Test
  void 열린_요청이_있으면_미확인이어도_새로_만들지_않는다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle first = open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    setStatus(first.requestId(), "UNCONFIRMED");

    RequestHandle second = open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);

    assertThat(second.created()).isFalse();
    assertThat(second.requestId()).isEqualTo(first.requestId());
    assertThat(count(room)).isEqualTo(1);
  }

  @Test
  void 상대_제안이_열린_채로_열면_역제안이라_거절한다() {
    UUID room = room();
    RequestTarget agenda = repairCase(room);
    open(room, RequestKind.PROPOSAL, agenda, PartySide.TENANT);

    assertThatThrownBy(() -> open(room, RequestKind.PROPOSAL, agenda, PartySide.LANDLORD))
        .isInstanceOf(IllegalStateException.class);

    // answered 다음 open이면 새 요청(05 proposal ③)
    at(
        AT,
        () -> {
          waits.answered(agenda, RequestKind.PROPOSAL, PartySide.LANDLORD);
          return null;
        });
    assertThat(open(room, RequestKind.PROPOSAL, agenda, PartySide.LANDLORD).created()).isTrue();
  }

  @Test
  void 답은_상대가_해야_하고_끝난_요청은_그대로다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle request = open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);

    answered(repair, RequestKind.DEFECT_CONFIRM, PartySide.TENANT); // 요청한 측: 답이 아님
    assertThat(status(request)).isEqualTo("WAITING");

    answered(repair, RequestKind.DEFECT_CONFIRM, PartySide.LANDLORD);
    assertThat(status(request)).isEqualTo("ANSWERED");

    // 이미 끝났으면 아무것도 하지 않는다(닫힌 요청을 되살리거나 바꾸지 않음)
    answered(repair, RequestKind.DEFECT_CONFIRM, PartySide.LANDLORD);
    at(
        AT,
        () -> {
          waits.close(repair, RequestKind.DEFECT_CONFIRM, ClosedReason.ROOM_ENDED);
          return null;
        });
    assertThat(status(request)).isEqualTo("ANSWERED");
  }

  @Test
  void 거둠은_요청한_측만_된다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle request = open(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);

    withdrawn(repair, PartySide.LANDLORD);
    assertThat(status(request)).isEqualTo("WAITING");

    withdrawn(repair, PartySide.TENANT);
    assertThat(status(request)).isEqualTo("WITHDRAWN");
  }

  @Test
  void 점검_확인은_방향마다_따로이고_닫기는_두_방향을_모두_닫는다() {
    UUID room = room();
    RequestTarget inspection = RequestTarget.of(TargetKind.INSPECTION, inspection(room));
    RequestHandle byTenant =
        open(room, RequestKind.INSPECTION_CONFIRM, inspection, PartySide.TENANT);
    RequestHandle byLandlord =
        open(room, RequestKind.INSPECTION_CONFIRM, inspection, PartySide.LANDLORD);
    assertThat(byLandlord.requestId()).isNotEqualTo(byTenant.requestId());

    // 집주인이 답하면 세입자가 보낸 쪽만 답함
    answered(inspection, RequestKind.INSPECTION_CONFIRM, PartySide.LANDLORD);
    assertThat(status(byTenant)).isEqualTo("ANSWERED");
    assertThat(status(byLandlord)).isEqualTo("WAITING");

    at(
        LATER,
        () -> {
          waits.close(inspection, RequestKind.INSPECTION_CONFIRM, ClosedReason.SHARING_STOPPED);
          return null;
        });
    Map<String, Object> closed = row(byLandlord.requestId());
    assertThat(closed)
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "SHARING_STOPPED");
    assertThat(((java.sql.Timestamp) closed.get("closed_at")).toInstant()).isEqualTo(LATER);
    assertThat(status(byTenant)).isEqualTo("ANSWERED");
  }

  @Test
  void restart는_없거나_닫혔으면_새로_열고_열려_있으면_묶는다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);

    RequestHandle first = restart(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);
    assertThat(first.created()).isTrue();

    RequestHandle bound = restart(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);
    assertThat(bound.created()).isFalse();
    assertThat(bound.requestId()).isEqualTo(first.requestId());

    answered(repair, RequestKind.CORRECTION_CONFIRM, PartySide.LANDLORD);
    RequestHandle reopened =
        restart(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);
    assertThat(reopened.created()).isTrue();
    assertThat(status(first)).isEqualTo("ANSWERED");
  }

  @Test
  void 제안을_바꾸면_미확인이던_같은_요청이_다시_기다림이다() {
    UUID room = room();
    RequestTarget agenda = repairCase(room);
    RequestHandle proposal = open(room, RequestKind.PROPOSAL, agenda, PartySide.TENANT);
    setStatus(proposal.requestId(), "UNCONFIRMED");

    RequestHandle changed = restart(room, RequestKind.PROPOSAL, agenda, PartySide.TENANT);

    assertThat(changed.requestId()).isEqualTo(proposal.requestId());
    assertThat(status(proposal)).isEqualTo("WAITING");
    assertThatThrownBy(() -> restart(room, RequestKind.PROPOSAL, agenda, PartySide.LANDLORD))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 미확인_고친_내용_확인에_또_고치면_같은_요청이_다시_기다림이다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle first = open(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);
    setStatus(first.requestId(), "UNCONFIRMED");

    // 03 1-4 "미확인 뒤 다시 고침", decisions 2026-11-27(#104): 새 요청을 열지 않는다
    RequestHandle again = restart(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);

    assertThat(again.created()).isFalse();
    assertThat(again.requestId()).isEqualTo(first.requestId());
    assertThat(status(first)).isEqualTo("WAITING");
    assertThat(count(room)).isEqualTo(1);
  }

  @Test
  void 열리는_요청은_미확인이어도_묶기만_하고_상태를_그대로_둔다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle defect = open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    setStatus(defect.requestId(), "UNCONFIRMED");

    restart(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);

    assertThat(status(defect)).isEqualTo("UNCONFIRMED");
  }

  @Test
  void 기다림이_시작된_고친_내용_확인에_더하면_더한_시각부터_재통지_기한을_다시_센다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle request = open(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);
    started(request.requestId(), AT);

    restart(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);

    // 03 1-4 "기한": 재통지 전이면 재통지 48시간을 마지막으로 더한 시각부터 다시 정함
    assertThat(row(request.requestId()))
        .containsEntry("renotify_due_at", Timestamp.from(LATER.plus(Duration.ofHours(48))))
        .containsEntry("first_notified_at", Timestamp.from(AT));
  }

  @Test
  void 재통지가_닿은_고친_내용_확인에_더하면_미확인_기한을_더한_시각부터_72시간으로_다시_정한다() {
    // 03 1-4 "기한": 재통지 뒤면 미확인 72시간을 다시 정함. 재통지는 요청당 한 번이라 다시 가지 않는다
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle request = open(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);
    started(request.requestId(), AT);
    renotified(request.requestId(), AT.plusSeconds(600)); // 더하기(LATER)보다 앞

    restart(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);

    assertThat(row(request.requestId()))
        .containsEntry("unconfirmed_due_at", Timestamp.from(LATER.plus(Duration.ofHours(72))))
        .containsEntry("status", "WAITING");
  }

  @Test
  void 재통지_뒤_미확인이_된_고친_내용_확인을_또_고치면_다시_기다림이고_미확인_기한은_그_시각부터_72시간이다() {
    // 03 1-4 "미확인 뒤 다시 고침"(#313): 같은 요청이 다시 기다림이 되어 그 시각부터 기한을 다시 센다
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle request = open(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);
    started(request.requestId(), AT);
    renotified(request.requestId(), AT.plusSeconds(600)); // 더하기(LATER)보다 앞
    setStatus(request.requestId(), "UNCONFIRMED");

    restart(room, RequestKind.CORRECTION_CONFIRM, repair, PartySide.TENANT);

    assertThat(row(request.requestId()))
        .containsEntry("status", "WAITING")
        .containsEntry("unconfirmed_due_at", Timestamp.from(LATER.plus(Duration.ofHours(72))));
  }

  @Test
  void 재통지가_닿은_진행_상황_묻기는_다시_물어도_저장한_기한이_그대로다() {
    // 72시간을 다시 정하는 근거는 고친 내용(03 1-4)과 제안(03 E)뿐이라 다른 종류로 넓히지 않는다
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle ask = open(room, RequestKind.PROGRESS_CHECK, repair, PartySide.TENANT);
    started(ask.requestId(), AT);
    Instant renotifiedAt = AT.plusSeconds(600);
    renotified(ask.requestId(), renotifiedAt);
    Map<String, Object> before = row(ask.requestId());

    restart(room, RequestKind.PROGRESS_CHECK, repair, PartySide.TENANT);

    assertThat(row(ask.requestId()))
        .containsEntry(
            "unconfirmed_due_at", Timestamp.from(renotifiedAt.plus(Duration.ofHours(24))))
        .containsEntry("renotify_due_at", before.get("renotify_due_at"));
  }

  @Test
  void 기다림이_시작된_열리는_요청은_보충해도_기한이_그대로다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle defect = open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    started(defect.requestId(), AT);

    restart(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);

    // 03 1-4 "열리는 요청의 기한은 보낸 뒤 고정"
    assertThat(row(defect.requestId()))
        .containsEntry("renotify_due_at", Timestamp.from(AT.plus(Duration.ofHours(48))));
  }

  @Test
  void 호실_단계에서_열_수_없는_종류는_restart가_거절한다() {
    UUID room = room();
    jdbc.update(
        "UPDATE state.room_record SET status = 'ENDED', ended_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    assertThat(waits.canOpen(room, RequestKind.DEFECT_CONFIRM)).isFalse();
    assertThat(waits.canOpen(room, RequestKind.CORRECTION_CONFIRM)).isTrue();
    assertThatThrownBy(
            () -> restart(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.TENANT))
        .isInstanceOf(IllegalStateException.class);
    assertThat(count(room)).isZero();
  }

  @Test
  void 정하지_않은_범위의_호실_전체_닫기는_조용히_넘기지_않고_예외다() {
    UUID room = room();

    assertThatThrownBy(
            () -> closeAll(room, ClosedReason.CLOSED_BY_BOTH, Set.of(RequestKind.DEFECT_CONFIRM)))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(
            () -> closeAll(room, ClosedReason.SHARING_STOPPED, Set.of(RequestKind.DEFECT_CONFIRM)))
        .isInstanceOf(IllegalArgumentException.class); // 공유 중단은 거주 종료 요청을 뺀 전부를 함께
    assertThatThrownBy(
            () -> closeAll(room, ClosedReason.SHARING_STOPPED, EnumSet.allOf(RequestKind.class)))
        .isInstanceOf(IllegalArgumentException.class); // 거주 종료 요청은 닫지 않는다
    assertThatThrownBy(
            () -> closeAll(room, ClosedReason.ROOM_ENDED, Set.of(RequestKind.CLOSE_CONFIRM)))
        .isInstanceOf(IllegalArgumentException.class); // 거주 종료는 넷을 함께
    assertThatThrownBy(() -> closeAll(room, ClosedReason.SETTLED, CloseAllScope.roomEndedKinds()))
        .isInstanceOf(IllegalArgumentException.class); // 정산 완료는 모든 종류를 함께
    assertThatThrownBy(() ->
            closeAll(room, ClosedReason.COUNTERPART_WITHDRAWN, Set.of(RequestKind.DEFECT_CONFIRM)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 거주_종료는_수리_3종의_열린_요청과_기다리던_종료_확인만_닫는다() {
    UUID room = room();
    UUID otherRoom = room();
    RequestHandle defect =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.TENANT);
    RequestHandle defectUnconfirmed =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.LANDLORD);
    setStatus(defectUnconfirmed.requestId(), "UNCONFIRMED");
    RequestHandle progress =
        open(room, RequestKind.PROGRESS_CHECK, repairCase(room), PartySide.TENANT);
    setStatus(progress.requestId(), "UNCONFIRMED");
    RequestHandle situation =
        open(room, RequestKind.SITUATION_CHECK, progressNote(room), PartySide.LANDLORD);
    RequestHandle situationUnconfirmed =
        open(room, RequestKind.SITUATION_CHECK, progressNote(room), PartySide.TENANT);
    setStatus(situationUnconfirmed.requestId(), "UNCONFIRMED");
    RequestHandle closeWaiting =
        open(room, RequestKind.CLOSE_CONFIRM, repairCase(room), PartySide.TENANT);
    RequestHandle closeUnconfirmed =
        open(room, RequestKind.CLOSE_CONFIRM, repairCase(room), PartySide.LANDLORD);
    setStatus(closeUnconfirmed.requestId(), "UNCONFIRMED");
    RequestHandle answered =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.TENANT);
    setStatus(answered.requestId(), "ANSWERED");
    RequestHandle correction =
        open(room, RequestKind.CORRECTION_CONFIRM, repairCase(room), PartySide.TENANT);
    RequestHandle elsewhere =
        open(otherRoom, RequestKind.DEFECT_CONFIRM, repairCase(otherRoom), PartySide.TENANT);

    int closed = closeAll(room, ClosedReason.ROOM_ENDED, CloseAllScope.roomEndedKinds());

    assertThat(closed).isEqualTo(6);
    for (RequestHandle h :
        java.util.List.of(
            defect, defectUnconfirmed, progress, situation, situationUnconfirmed, closeWaiting)) {
      assertThat(row(h.requestId()))
          .containsEntry("status", "CLOSED")
          .containsEntry("closed_reason", "ROOM_ENDED");
      assertThat(((java.sql.Timestamp) row(h.requestId()).get("closed_at")).toInstant())
          .isEqualTo(LATER);
    }
    assertThat(status(closeUnconfirmed)).isEqualTo("UNCONFIRMED");
    assertThat(status(answered)).isEqualTo("ANSWERED");
    assertThat(status(correction)).isEqualTo("WAITING");
    assertThat(status(elsewhere)).isEqualTo("WAITING");

    // 다시 불러도 이미 닫힌 것은 그대로(닫힌 이유·시각 유지)
    assertThat(
            at(
                LATER.plusSeconds(60),
                () ->
                    waits.closeAll(room, ClosedReason.ROOM_ENDED, CloseAllScope.roomEndedKinds())))
        .isZero();
    assertThat(((java.sql.Timestamp) row(defect.requestId()).get("closed_at")).toInstant())
        .isEqualTo(LATER);
  }

  @Test
  void 공유_중단은_양방향의_기다리던_요청과_열린_진행_상황_묻기를_닫고_거주_종료_요청과_미확인은_남긴다() {
    UUID room = room();
    UUID otherRoom = room();
    RequestHandle defect =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.TENANT);
    RequestHandle defectOther =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.LANDLORD);
    RequestHandle defectUnconfirmed =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.LANDLORD);
    setStatus(defectUnconfirmed.requestId(), "UNCONFIRMED");
    RequestHandle progressUnconfirmed =
        open(room, RequestKind.PROGRESS_CHECK, repairCase(room), PartySide.TENANT);
    setStatus(progressUnconfirmed.requestId(), "UNCONFIRMED");
    RequestHandle progress =
        open(room, RequestKind.PROGRESS_CHECK, repairCase(room), PartySide.LANDLORD);
    RequestHandle correction =
        open(room, RequestKind.CORRECTION_CONFIRM, repairCase(room), PartySide.TENANT);
    RequestHandle closeUnconfirmed =
        open(room, RequestKind.CLOSE_CONFIRM, repairCase(room), PartySide.LANDLORD);
    setStatus(closeUnconfirmed.requestId(), "UNCONFIRMED");
    RequestHandle situation =
        open(room, RequestKind.SITUATION_CHECK, progressNote(room), PartySide.LANDLORD);
    RequestHandle situationUnconfirmed =
        open(room, RequestKind.SITUATION_CHECK, progressNote(room), PartySide.TENANT);
    setStatus(situationUnconfirmed.requestId(), "UNCONFIRMED");
    RequestHandle endRequest =
        open(room, RequestKind.END_REQUEST, RequestTarget.roomRecord(room), PartySide.TENANT);
    RequestHandle answered =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.TENANT);
    setStatus(answered.requestId(), "ANSWERED");
    RequestHandle elsewhere =
        open(otherRoom, RequestKind.DEFECT_CONFIRM, repairCase(otherRoom), PartySide.TENANT);

    int closed = closeAll(room, ClosedReason.SHARING_STOPPED, CloseAllScope.sharingStoppedKinds());

    assertThat(closed).isEqualTo(6);
    for (RequestHandle h :
        java.util.List.of(
            defect, defectOther, progressUnconfirmed, progress, correction, situation)) {
      assertThat(row(h.requestId()))
          .containsEntry("status", "CLOSED")
          .containsEntry("closed_reason", "SHARING_STOPPED");
      assertThat(((java.sql.Timestamp) row(h.requestId()).get("closed_at")).toInstant())
          .isEqualTo(LATER);
    }
    assertThat(status(situationUnconfirmed)).isEqualTo("UNCONFIRMED");
    // 미확인은 늦은 답으로 남고, 유효한 거주 종료 요청은 계속 답할 수 있다(03 B 예외)
    assertThat(status(defectUnconfirmed)).isEqualTo("UNCONFIRMED");
    assertThat(status(closeUnconfirmed)).isEqualTo("UNCONFIRMED");
    assertThat(status(endRequest)).isEqualTo("WAITING");
    assertThat(status(answered)).isEqualTo("ANSWERED");
    assertThat(status(elsewhere)).isEqualTo("WAITING");
  }

  @Test
  void 거주_종료로_닫힌_요청은_늦은_답에도_닫힌_그대로다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    RequestHandle defect = open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    closeAll(room, ClosedReason.ROOM_ENDED, CloseAllScope.roomEndedKinds());

    at(
        LATER.plusSeconds(60),
        () -> {
          waits.answered(repair, RequestKind.DEFECT_CONFIRM, PartySide.LANDLORD);
          return null;
        });

    assertThat(row(defect.requestId()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "ROOM_ENDED");
  }

  @Test
  void 탈퇴로_닫힌_요청은_늦게_온_전달_증거로_다시_열리지_않는다() {
    UUID room = room();
    RequestHandle request =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.TENANT);
    Instant delivered = LATER.minusSeconds(600);
    started(request.requestId(), delivered);

    closeAll(room, ClosedReason.COUNTERPART_WITHDRAWN, EnumSet.allOf(RequestKind.class));
    started(request.requestId(), delivered.minusSeconds(300)); // 더 이른 증거가 닫힌 뒤 도착

    Map<String, Object> row = row(request.requestId());
    assertThat(row)
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "COUNTERPART_WITHDRAWN");
    assertThat(((java.sql.Timestamp) row.get("first_notified_at")).toInstant())
        .isEqualTo(delivered);
    assertThat(((java.sql.Timestamp) row.get("renotify_due_at")).toInstant())
        .isEqualTo(delivered.plusSeconds(48 * 3600));
  }

  @Test
  void 탈퇴는_그_호실의_열린_요청을_양방향_모두_닫는다() {
    UUID room = room();
    UUID otherRoom = room();
    RequestHandle mine = open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.TENANT);
    RequestHandle theirs =
        open(room, RequestKind.CLOSE_CONFIRM, repairCase(room), PartySide.LANDLORD);
    setStatus(theirs.requestId(), "UNCONFIRMED");
    RequestHandle answered =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.LANDLORD);
    setStatus(answered.requestId(), "ANSWERED");
    RequestHandle elsewhere =
        open(otherRoom, RequestKind.DEFECT_CONFIRM, repairCase(otherRoom), PartySide.TENANT);

    int closed =
        closeAll(room, ClosedReason.COUNTERPART_WITHDRAWN, EnumSet.allOf(RequestKind.class));

    assertThat(closed).isEqualTo(2);
    assertThat(row(mine.requestId()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "COUNTERPART_WITHDRAWN");
    assertThat(((java.sql.Timestamp) row(mine.requestId()).get("closed_at")).toInstant())
        .isEqualTo(LATER);
    assertThat(status(theirs)).isEqualTo("CLOSED");
    assertThat(status(answered)).isEqualTo("ANSWERED");
    assertThat(status(elsewhere)).isEqualTo("WAITING");
  }

  @Test
  void 초대_거절은_초대한_측이_요청한_열린_요청만_모든_종류_닫는다() {
    UUID room = room();
    UUID otherRoom = room();
    // 초대한 측(세입자)이 요청한 것: 기다림·미확인은 닫고, 이미 답한 것은 그대로
    RequestTarget defectTarget = repairCase(room);
    RequestHandle defect = open(room, RequestKind.DEFECT_CONFIRM, defectTarget, PartySide.TENANT);
    RequestHandle inspectionConfirm =
        open(
            room,
            RequestKind.INSPECTION_CONFIRM,
            RequestTarget.of(TargetKind.INSPECTION, inspection(room)),
            PartySide.TENANT);
    setStatus(inspectionConfirm.requestId(), "UNCONFIRMED");
    RequestTarget done = repairCase(room);
    RequestHandle answered = open(room, RequestKind.DEFECT_CONFIRM, done, PartySide.TENANT);
    answered(done, RequestKind.DEFECT_CONFIRM, PartySide.LANDLORD);
    // 반대 방향(거절한 측이 요청한 것)과 다른 호실은 그대로
    RequestHandle theirs =
        open(room, RequestKind.CLOSE_CONFIRM, repairCase(room), PartySide.LANDLORD);
    RequestHandle elsewhere =
        open(otherRoom, RequestKind.DEFECT_CONFIRM, repairCase(otherRoom), PartySide.TENANT);

    int closed =
        at(
            LATER,
            () -> waits.closeRequestedBy(room, PartySide.TENANT, ClosedReason.INVITE_REJECTED));

    assertThat(closed).isEqualTo(2);
    for (RequestHandle h : java.util.List.of(defect, inspectionConfirm)) {
      // V19 CHECK가 새 이유를 받는다
      assertThat(row(h.requestId()))
          .containsEntry("status", "CLOSED")
          .containsEntry("closed_reason", "INVITE_REJECTED");
      assertThat(((java.sql.Timestamp) row(h.requestId()).get("closed_at")).toInstant())
          .isEqualTo(LATER);
    }
    assertThat(status(answered)).isEqualTo("ANSWERED");
    assertThat(status(theirs)).isEqualTo("WAITING");
    assertThat(status(elsewhere)).isEqualTo("WAITING");

    // 같은 거절을 다시 처리해도 이미 닫힌 것은 세지 않고 시각도 그대로
    assertThat(
            at(
                LATER.plusSeconds(60),
                () -> waits.closeRequestedBy(room, PartySide.TENANT, ClosedReason.INVITE_REJECTED)))
        .isZero();

    // 닫은 뒤 늦게 온 답·전달 증거도 다시 열지 않는다
    answered(defectTarget, RequestKind.DEFECT_CONFIRM, PartySide.LANDLORD);
    started(defect.requestId(), LATER.minusSeconds(30));
    assertThat(row(defect.requestId()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "INVITE_REJECTED");
    assertThat(((java.sql.Timestamp) row(defect.requestId()).get("closed_at")).toInstant())
        .isEqualTo(LATER);
  }

  @Test
  void 초대_거절은_방향_없는_closeAll로_닫지_않고_한_방향_닫기는_거절_이유만_받는다() {
    UUID room = room();
    RequestHandle request =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.LANDLORD);

    assertThatThrownBy(
            () -> closeAll(room, ClosedReason.INVITE_REJECTED, EnumSet.allOf(RequestKind.class)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            at(
                LATER,
                () -> waits.closeRequestedBy(room, PartySide.LANDLORD, ClosedReason.ROOM_ENDED)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(status(request)).isEqualTo("WAITING");
  }

  @Test
  void 정산_완료는_그_호실의_열린_요청을_양방향_모두_닫는다() {
    UUID room = room();
    UUID otherRoom = room();
    RequestHandle mine = open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.TENANT);
    RequestHandle theirs =
        open(room, RequestKind.CLOSE_CONFIRM, repairCase(room), PartySide.LANDLORD);
    setStatus(theirs.requestId(), "UNCONFIRMED");
    RequestHandle answered =
        open(room, RequestKind.DEFECT_CONFIRM, repairCase(room), PartySide.LANDLORD);
    setStatus(answered.requestId(), "ANSWERED");
    RequestHandle elsewhere =
        open(otherRoom, RequestKind.DEFECT_CONFIRM, repairCase(otherRoom), PartySide.TENANT);

    int closed = closeAll(room, ClosedReason.SETTLED, EnumSet.allOf(RequestKind.class));

    assertThat(closed).isEqualTo(2);
    assertThat(row(mine.requestId()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "SETTLED");
    assertThat(((java.sql.Timestamp) row(mine.requestId()).get("closed_at")).toInstant())
        .isEqualTo(LATER);
    assertThat(row(theirs.requestId()))
        .containsEntry("status", "CLOSED")
        .containsEntry("closed_reason", "SETTLED");
    assertThat(status(answered)).isEqualTo("ANSWERED");
    assertThat(status(elsewhere)).isEqualTo("WAITING");
  }

  @Test
  void 조회는_쓰기와_같은_행을_읽는다() {
    UUID room = room();
    UUID otherRoom = room();
    RequestTarget repair = repairCase(room);
    open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    RequestHandle unconfirmed =
        open(room, RequestKind.CLOSE_CONFIRM, repairCase(room), PartySide.TENANT);
    setStatus(unconfirmed.requestId(), "UNCONFIRMED");
    open(room, RequestKind.CLOSE_CONFIRM, repairCase(room), PartySide.LANDLORD);
    open(otherRoom, RequestKind.DEFECT_CONFIRM, repairCase(otherRoom), PartySide.TENANT);
    RequestTarget done = repairCase(room);
    open(room, RequestKind.DEFECT_CONFIRM, done, PartySide.TENANT);
    answered(done, RequestKind.DEFECT_CONFIRM, PartySide.LANDLORD);

    assertThat(waits.awaiting(room, PartySide.LANDLORD))
        .extracting(RequestView::status)
        .containsExactlyInAnyOrder(RequestStatus.WAITING, RequestStatus.UNCONFIRMED);
    assertThat(waits.latest(RequestKind.DEFECT_CONFIRM, done))
        .map(RequestView::status)
        .contains(RequestStatus.ANSWERED);
    assertThatThrownBy(() ->
            waits.latest(
                RequestKind.INSPECTION_CONFIRM,
                RequestTarget.of(TargetKind.INSPECTION, UUID.randomUUID())))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 요청_기준_혼자_진행은_미확인일_때만_열린다() {
    UUID room = room();
    RequestTarget repair = repairCase(room);
    SoloQuery query = new SoloQuery(room, RequestKind.CLOSE_CONFIRM, repair, PartySide.TENANT);
    assertThat(waits.canGoSolo(query).allowed()).isFalse();

    RequestHandle request = open(room, RequestKind.CLOSE_CONFIRM, repair, PartySide.TENANT);
    assertThat(waits.canGoSolo(query).allowed()).isFalse();

    setStatus(request.requestId(), "UNCONFIRMED");
    SoloCheck check = waits.canGoSolo(query);
    assertThat(check.allowed()).isTrue();
    assertThat(check.reason()).isEqualTo(SoloReason.UNCONFIRMED);
    // 상대 쪽(요청하지 않은 측)에는 열리지 않는다
    assertThat(
            waits
                .canGoSolo(
                    new SoloQuery(room, RequestKind.CLOSE_CONFIRM, repair, PartySide.LANDLORD))
                .allowed())
        .isFalse();
  }

  // ---- 도우미 ----

  @Test
  void 다시_보낸_문자도_최종_실패하면_기다림_그대로_문자가_가지_않음으로_혼자_진행이_열린다() {
    UUID room = room();
    UUID landlord = landlordParty(room);
    RequestTarget repair = repairCase(room);
    SoloQuery query = new SoloQuery(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    RequestHandle request = open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    UUID first = sms(room, request.requestId(), landlord, "FAILED", null, AT);

    // 처음 실패만으로는 열리지 않는다(번호를 고치거나 다시 보낼 수 있음)
    assertThat(waits.canGoSolo(query).allowed()).isFalse();

    UUID resent = sms(room, request.requestId(), landlord, "REQUESTED", first, LATER);
    assertThat(waits.canGoSolo(query).allowed()).isFalse(); // 다시 보낸 것이 아직 가는 중

    Instant failedAt = LATER.plusSeconds(60);
    jdbc.update(
        "UPDATE state.notice SET status = 'FAILED', failed_at = ? WHERE id = ?",
        java.sql.Timestamp.from(failedAt),
        resent);
    entityManager.clear(); // 테스트 트랜잭션 안이라 앞서 읽은 통지를 버린다
    SoloCheck check = waits.canGoSolo(query);
    assertThat(check.allowed()).isTrue();
    assertThat(check.reason()).isEqualTo(SoloReason.SMS_UNDELIVERED);
    assertThat(check.since()).isEqualTo(failedAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
    // 상대 미확인으로 바꾸지 않는다(NOTI-6a)
    assertThat(requests.findById(request.requestId()).orElseThrow().getStatus())
        .isEqualTo(RequestStatus.WAITING);
    // 운영 원인(확인됐든 아니든)의 실패는 근거가 아니다(#588). 요청은 기다림 그대로
    for (String cause : java.util.List.of("OPERATIONAL", "OPERATIONAL_SUSPECTED")) {
      jdbc.update("UPDATE state.notice SET failure_cause = ? WHERE id = ?", cause, resent);
      entityManager.clear();
      assertThat(waits.canGoSolo(query).allowed()).as(cause).isFalse();
    }
    jdbc.update("UPDATE state.notice SET failure_cause = NULL WHERE id = ?", resent);
    entityManager.clear();
    // 요청하지 않은 측에는 열리지 않는다
    assertThat(
            waits
                .canGoSolo(
                    new SoloQuery(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.LANDLORD))
                .allowed())
        .isFalse();
    // 이미 답했거나 닫힌 요청은 실패 이력이 남아도 열리지 않는다
    setStatus(request.requestId(), "ANSWERED");
    entityManager.clear();
    assertThat(waits.canGoSolo(query).allowed()).isFalse();
  }

  @Test
  void 문자가_가지_않음은_뒤에_새로_보낸_문자가_있거나_기다림이_시작됐으면_열리지_않는다() {
    UUID room = room();
    UUID landlord = landlordParty(room);
    RequestTarget repair = repairCase(room);
    SoloQuery query = new SoloQuery(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    RequestHandle request = open(room, RequestKind.DEFECT_CONFIRM, repair, PartySide.TENANT);
    UUID first = sms(room, request.requestId(), landlord, "FAILED", null, AT);
    sms(room, request.requestId(), landlord, "FAILED", first, LATER);

    // 번호를 고쳐 새로 보낸 문자가 마지막이면 그 통지를 따른다
    UUID fresh =
        sms(room, request.requestId(), landlord, "REQUESTED", null, LATER.plusSeconds(120));
    assertThat(waits.canGoSolo(query).allowed()).isFalse();
    // 그 문자가 보내기 전 취소됐으면 다시 앞의 실패가 마지막이다
    jdbc.update("UPDATE state.notice SET status = 'CANCELLED' WHERE id = ?", fresh);
    entityManager.clear();
    assertThat(waits.canGoSolo(query).allowed()).isTrue();

    // 서비스 안 알림 열람 등으로 기다림이 시작됐으면 받은 것이라 미확인 타이머를 따른다
    started(request.requestId(), LATER.plusSeconds(300));
    entityManager.clear();
    assertThat(waits.canGoSolo(query).allowed()).isFalse();
  }

  @Test
  void 상대가_탈퇴했으면_요청을_만들지_않고_행동은_막지_않는다() {
    UUID room = room();
    withdrawnLandlord(room);
    RequestTarget repair = repairCase(room);

    RequestHandle handle = open(room, RequestKind.CLOSE_CONFIRM, repair, PartySide.TENANT);
    RequestHandle restarted =
        restart(room, RequestKind.CORRECTION_CONFIRM, repairCase(room), PartySide.TENANT);

    assertThat(handle).isEqualTo(RequestHandle.notOpened());
    assertThat(handle.opened()).isFalse();
    assertThat(restarted.opened()).isFalse();
    assertThat(count(room)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.notice WHERE room_record_id = ?", Integer.class, room))
        .isZero();
  }

  @Test
  void canAsk는_종류마다_받을_자리를_본다() {
    UUID room = room();
    landlordParty(room); // 초대됨(연결 전)
    entityManager.flush();

    assertThat(waits.canAsk(room, RequestKind.DEFECT_CONFIRM, PartySide.TENANT)).isTrue();
    assertThat(waits.canAsk(room, RequestKind.INSPECTION_CONFIRM, PartySide.TENANT)).isTrue();
    assertThat(waits.canAsk(room, RequestKind.AMOUNT_CONFIRM, PartySide.TENANT)).isFalse();
    assertThat(waits.canAsk(room, RequestKind.PROPOSAL, PartySide.TENANT)).isFalse();

    UUID withdrawnRoom = room();
    withdrawnLandlord(withdrawnRoom);
    assertThat(waits.canAsk(withdrawnRoom, RequestKind.DEFECT_CONFIRM, PartySide.TENANT)).isFalse();
  }

  private void withdrawnLandlord(UUID room) {
    jdbc.update(
        "INSERT INTO state.party (id, room_record_id, side, status, created_at, version)"
            + " VALUES (?, ?, 'LANDLORD', 'WITHDRAWN', now(), 0)",
        UUID.randomUUID(),
        room);
  }

  @Test
  void 기다리는_요청도_상대가_번호를_비운_초대됨이면_수신_거부로_혼자_진행한다() {
    UUID room = room();
    UUID party = landlordParty(room);
    // 문자를 그만 받아 번호를 비운 초대됨 자리(03 K, #568)
    jdbc.update("UPDATE state.party SET invite_phone = NULL WHERE id = ?", party);
    RequestTarget defect = repairCase(room);
    open(room, RequestKind.DEFECT_CONFIRM, defect, PartySide.TENANT);
    RequestTarget close = repairCase(room);
    open(room, RequestKind.CLOSE_CONFIRM, close, PartySide.TENANT);
    entityManager.flush();

    // #83 (가): 요청 상태는 기다림 그대로이고 성립 시각이 없다
    assertThat(
            waits.canGoSolo(
                new SoloQuery(room, RequestKind.DEFECT_CONFIRM, defect, PartySide.TENANT)))
        .isEqualTo(SoloCheck.allowedBecause(SoloReason.OPTED_OUT));
    assertThat(statusOf(room, RequestKind.DEFECT_CONFIRM)).isEqualTo("WAITING");
    // 수리 종료는 수신 거부로 혼자 하지 않는다(#113 ③')
    assertThat(
            waits
                .canGoSolo(new SoloQuery(room, RequestKind.CLOSE_CONFIRM, close, PartySide.TENANT))
                .allowed())
        .isFalse();
    // 요청한 측이 아니면 그 요청이 없다
    assertThat(
            waits
                .canGoSolo(
                    new SoloQuery(room, RequestKind.DEFECT_CONFIRM, defect, PartySide.LANDLORD))
                .allowed())
        .isFalse();

    // 다시 초대해 번호가 생기면 풀린다
    jdbc.update("UPDATE state.party SET invite_phone = '01012345678' WHERE id = ?", party);
    entityManager.clear();
    assertThat(
            waits
                .canGoSolo(
                    new SoloQuery(room, RequestKind.DEFECT_CONFIRM, defect, PartySide.TENANT))
                .allowed())
        .isFalse();
  }

  private String statusOf(UUID room, RequestKind kind) {
    return jdbc.queryForObject(
        "SELECT status FROM state.response_request WHERE room_record_id = ? AND kind = ?",
        String.class,
        room,
        kind.name());
  }

  private UUID landlordParty(UUID room) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        // 초대 번호가 있는 초대됨 자리. 번호가 비면 문자를 그만 받은 자리(optedOut, #568)라 따로 비운다
        "INSERT INTO state.party (id, room_record_id, side, invite_phone, status, created_at, version)"
            + " VALUES (?, ?, 'LANDLORD', '01000000000', 'INVITED', now(), 0)",
        id,
        room);
    return id;
  }

  private UUID sms(
      UUID room, UUID request, UUID party, String status, UUID resendOf, Instant createdAt) {
    UUID id = UUID.randomUUID();
    boolean failed = status.equals("FAILED");
    boolean sent = status.equals("SENT");
    jdbc.update(
        "INSERT INTO state.notice (id, room_record_id, response_request_id, recipient_party_id,"
            + " kind, channel, status, resend_of_notice_id, scheduled_for, sent_at, failed_at,"
            + " next_poll_at, delivery_check_due_at, created_at, version)"
            + " VALUES (?, ?, ?, ?, 'REQUEST', 'SMS', ?, ?, ?, ?, ?, ?, ?, ?, 0)",
        id,
        room,
        request,
        party,
        status,
        resendOf,
        java.sql.Timestamp.from(createdAt),
        sent ? java.sql.Timestamp.from(createdAt) : null,
        failed ? java.sql.Timestamp.from(createdAt.plusSeconds(30)) : null,
        sent ? java.sql.Timestamp.from(createdAt.plusSeconds(60)) : null,
        sent ? java.sql.Timestamp.from(createdAt.plusSeconds(3 * 24 * 3600)) : null,
        java.sql.Timestamp.from(createdAt));
    return id;
  }

  private RequestHandle open(UUID room, RequestKind kind, RequestTarget target, PartySide side) {
    return at(AT, () -> waits.open(command(room, kind, target, side)));
  }

  private RequestHandle restart(UUID room, RequestKind kind, RequestTarget target, PartySide side) {
    return at(LATER, () -> waits.restart(command(room, kind, target, side)));
  }

  private void answered(RequestTarget target, RequestKind kind, PartySide side) {
    at(
        LATER,
        () -> {
          waits.answered(target, kind, side);
          return null;
        });
  }

  private void withdrawn(RequestTarget target, PartySide side) {
    at(
        LATER,
        () -> {
          waits.withdrawn(target, RequestKind.CORRECTION_CONFIRM, side);
          return null;
        });
  }

  private int closeAll(UUID room, ClosedReason reason, Set<RequestKind> kinds) {
    return at(LATER, () -> waits.closeAll(room, reason, kinds));
  }

  /** 통지가 닿은 것처럼 기다림을 시작한다(작업자가 같은 엔티티 메서드를 부름). */
  private void started(UUID requestId, Instant at) {
    entityManager.flush();
    requests.findById(requestId).orElseThrow().startWaiting(at, Duration.ofHours(48));
    entityManager.flush();
  }

  /** 재통지가 닿은 것처럼 미확인 기한을 적는다(작업자가 같은 엔티티 메서드를 부름). */
  private void renotified(UUID requestId, Instant at) {
    entityManager.flush();
    requests.findById(requestId).orElseThrow().renotifyReached(at, Duration.ofHours(24));
    entityManager.flush();
  }

  private <T> T at(Instant at, Supplier<T> work) {
    T result = RequestContextTestSupport.within(requestContext, at, work);
    entityManager.flush();
    return result;
  }

  private static OpenRequestCommand command(
      UUID room, RequestKind kind, RequestTarget target, PartySide side) {
    return new OpenRequestCommand(room, kind, target, side);
  }

  private RequestTarget repairCase(UUID room) {
    return RequestTarget.of(TargetKind.REPAIR_CASE, repair(room));
  }

  /** 이 호실 수리 건의 진행 상황 하나(상황 변화 확인의 대상). */
  private RequestTarget progressNote(UUID room) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO record.progress_note (id, room_record_id, repair_case_id, side, text,"
            + " created_at) VALUES (?, ?, ?, 'LANDLORD', '업체 불렀어요', CURRENT_TIMESTAMP)",
        id,
        room,
        repair(room));
    return RequestTarget.of(TargetKind.PROGRESS_NOTE, id);
  }

  private UUID inspection(UUID room) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO inspection (id, room_record_id, kind, author_side, status, created_at, version)
        VALUES (?, ?, 'MOVE_IN', 'TENANT', 'DRAFT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        room);
    return id;
  }

  /** 미확인은 아직 타이머가 없어 JDBC로 만든다. 1차 캐시를 비워 다음 조회가 DB 값을 읽게 한다. */
  private void setStatus(UUID requestId, String status) {
    entityManager.flush();
    jdbc.update("UPDATE state.response_request SET status = ? WHERE id = ?", status, requestId);
    entityManager.clear();
  }

  private String status(RequestHandle handle) {
    return (String) row(handle.requestId()).get("status");
  }

  private Map<String, Object> row(UUID requestId) {
    entityManager.flush();
    return jdbc.queryForMap(
        "SELECT status, closed_reason, closed_at, first_notified_at, renotify_due_at,"
            + " unconfirmed_due_at"
            + " FROM state.response_request WHERE id = ?",
        requestId);
  }

  private int count(UUID room) {
    entityManager.flush();
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.response_request WHERE room_record_id = ?",
        Integer.class,
        room);
  }
}
