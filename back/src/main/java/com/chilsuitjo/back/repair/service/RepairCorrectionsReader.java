package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.correction.dto.CorrectionView;
import com.chilsuitjo.back.correction.rule.CorrectionStatus;
import com.chilsuitjo.back.correction.rule.CorrectionTargetKind;
import com.chilsuitjo.back.correction.rule.CorrectionTransitions;
import com.chilsuitjo.back.correction.service.CorrectionReader;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import com.chilsuitjo.back.photo.dto.PhotoTarget;
import com.chilsuitjo.back.photo.rule.PhotoTargetType;
import com.chilsuitjo.back.photo.service.PhotoService;
import com.chilsuitjo.back.repair.dto.RepairCaseDetail;
import com.chilsuitjo.back.repair.rule.RepairSight;
import com.chilsuitjo.back.room.dto.RoomAccess;
import com.chilsuitjo.back.room.service.RoomQueryService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class RepairCorrectionsReader {

  private static final String RESPOND = "respond";
  private static final String WITHDRAW = "withdraw";
  private static final String RESUBMIT = "resubmit";

  private final CorrectionReader correctionReader;
  private final RoomQueryService rooms;
  private final PhotoService photos;
  private final Clock clock;

  /**
   * 수리 건 내용과 지불의 고친 내용(06 REP-7, MONEY-2). 버튼은 실제 요청과 같은 판단이다: 호실 단위 거절은 {@code
   * RoomGate.rejection}, 고친 내용 규칙은 {@code CorrectionTransitions.canRespond}·{@code canWithdraw}이고
   * 지금 상태로 계산한다(상세의 {@code availableActions}와 같음). 처리 완료(양측)된 수리 건이면 보류·이견이던 것도 맞아요로 바꾸지 못해 응답 버튼이
   * 없다(REP-7k, #287 리뷰).
   *
   * <p>다시 보낼 때 더한 근거 사진은 그 고친 내용({@code CORRECTION_REQUEST})에 붙어 있어 고친 내용마다 {@code photos}로 준다(원인
   * 설명과 같이 한 번에 부름, #296 리뷰).
   *
   * <p>공유를 그만둔 뒤({@code asOf})에는 그 시각까지 고친 것과 보는 사람 자신이 고친 것만 보이고, 응답도 그 시각까지의 응답과 보는 사람 자신의 응답 중
   * 마지막으로 보여 준다(03 6-6 9번, 불변식 18). 그래서 그만두기 전에 보류·이견이었고 그 뒤 상대가 맞아요로 바꿨으면 보류·이견과 그 사유가 그대로 보인다.
   * 상대가 탈퇴했으면 중단 동안 탈퇴자가 고친 것만 빼고 응답은 지금 값이다({@link RepairSight}, 상세 Javadoc).
   */
  List<RepairCaseDetail.Correction> read(
      CorrectionTargetKind kind,
      UUID targetId,
      boolean closedByBoth,
      Supplier<Instant> lastRerequestAt,
      RoomGate gate,
      RepairSight sight,
      RoomAccess access) {
    Instant asOf = sight.asOf();
    PartySide viewer = gate.side();
    boolean respondable = !closedByBoth && gate.rejection(ActionType.RESPOND_CORRECTION).isEmpty();
    boolean withdrawable = gate.rejection(ActionType.WITHDRAW_CORRECTION).isEmpty();
    boolean resubmittable =
        !closedByBoth && gate.rejection(ActionType.RESUBMIT_CORRECTION).isEmpty();
    List<CorrectionView> all = correctionReader.findByRecord(kind, targetId);
    Set<UUID> canResubmit =
        resubmittable && all.stream().anyMatch(v -> v.status() == CorrectionStatus.REJECTED)
            ? correctionReader.resubmittable(
                access.roomRecordId(), all, viewer, lastRerequestAt.get(), clock.instant())
            : Set.of();
    List<CorrectionView> visible =
        all.stream().filter(view -> sight.sees(view.requestedBySide(), view.createdAt())).toList();
    if (visible.isEmpty()) {
      return List.of();
    }
    List<PhotoTarget> targets =
        visible.stream()
            .<PhotoTarget>map(
                view -> new PhotoTarget.Ref(PhotoTargetType.CORRECTION_REQUEST, view.id()))
            .toList();
    Map<PhotoTarget, List<PhotoCard>> cards = photos.cards(access, targets);
    List<RepairCaseDetail.Correction> result = new ArrayList<>();
    for (CorrectionView view : visible) {
      RepairQueryService.Shown shown = RepairQueryService.shownAnswer(view, viewer, asOf);
      List<String> buttons = new ArrayList<>();
      if (respondable
          && CorrectionTransitions.canRespond(view.status(), view.requestedBySide(), viewer)) {
        buttons.add(RESPOND);
      }
      if (withdrawable
          && CorrectionTransitions.canWithdraw(view.status(), view.requestedBySide(), viewer)) {
        buttons.add(WITHDRAW);
      }
      if (canResubmit.contains(view.id())) {
        buttons.add(RESUBMIT);
      }
      String newPartName =
          RepairCorrectable.ROOM_PART_ID.equals(view.field()) && view.newValue() != null
              ? rooms
                  .findPartAsSeenBy(
                      access.roomRecordId(),
                      UUID.fromString(view.newValue().toString()),
                      access.memberId())
                  .name()
              : null;
      result.add(
          new RepairCaseDetail.Correction(
              view.id(),
              view.field(),
              view.newValue(),
              newPartName,
              view.requestedBySide(),
              view.reason(),
              shown.status(),
              shown.answer(),
              shown.reason(),
              shown.at(),
              view.closedReason(),
              view.createdAt(),
              cards.getOrDefault(
                  new PhotoTarget.Ref(PhotoTargetType.CORRECTION_REQUEST, view.id()), List.of()),
              List.copyOf(buttons)));
    }
    return List.copyOf(result);
  }
}
