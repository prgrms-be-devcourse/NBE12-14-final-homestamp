package com.chilsuitjo.back.action.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.SupplementView;
import com.chilsuitjo.back.action.entity.Supplement;
import com.chilsuitjo.back.action.repository.SupplementRepository;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 보충 기록을 읽는 창구(#728, 06 4-6·4-7 {@code supplements}, 4-3 경과·내려받기 {@code reason}). 쓰기는 {@link
 * SupplementWriter}다.
 *
 * <p>보이는 범위는 여기서 정하지 않는다. 보충 한 줄은 그 보충 행동과 같은 측·같은 시각이라(05 2-3), 부르는 쪽이 그 행동을 거르는 판단(측, 시각)을 그대로
 * 넘긴다. 그래서 공유 중단({@code asOf})·탈퇴 기준 시각 규칙을 두 번 만들지 않는다.
 */
@Service
@RequiredArgsConstructor
public class SupplementReader {

  /** 설명이 보충 행동의 {@code reason}으로 보이는 행동 종류. */
  public static final Set<ActionType> SUPPLEMENT_ACTIONS =
      Set.of(ActionType.SUPPLEMENT, ActionType.SUPPLEMENT_PAYMENT, ActionType.SUPPLEMENT_ITEM);

  private static final Comparator<Supplement> ORDER =
      Comparator.comparing(Supplement::getCreatedAt).thenComparing(Supplement::getId);

  private final SupplementRepository supplements;

  /**
   * 대상마다 보이는 보충을 남긴 순서로. 보충이 없는 대상은 결과에 없다(부르는 쪽이 빈 목록으로 채운다).
   *
   * @param kind {@code REPAIR_CASE}·{@code PAYMENT}·{@code INSPECTION_ITEM} 중 하나
   * @param sees 보충한 측과 시각을 받아 보는 사람에게 그 보충 행동이 보이는지
   */
  @Transactional(readOnly = true)
  public Map<UUID, List<SupplementView>> read(
      UUID roomRecordId,
      TargetKind kind,
      Collection<UUID> targetIds,
      BiPredicate<PartySide, Instant> sees) {
    if (targetIds.isEmpty()) {
      return Map.of();
    }
    List<Supplement> rows =
        switch (kind) {
          case REPAIR_CASE ->
              supplements.findByRoomRecordIdAndRepairCaseIdIn(roomRecordId, targetIds);
          case PAYMENT -> supplements.findByRoomRecordIdAndPaymentIdIn(roomRecordId, targetIds);
          case INSPECTION_ITEM ->
              supplements.findByRoomRecordIdAndInspectionItemIdIn(roomRecordId, targetIds);
          default -> throw new IllegalArgumentException("보충이 없는 대상이에요: " + kind);
        };
    Map<UUID, List<SupplementView>> out = new LinkedHashMap<>();
    rows.stream()
        .filter(row -> sees.test(row.getSide(), row.getCreatedAt()))
        .sorted(ORDER)
        .forEach(row -> out.computeIfAbsent(targetOf(row), id -> new ArrayList<>()).add(view(row)));
    out.replaceAll((id, list) -> List.copyOf(list));
    return out;
  }

  /** 경과·내려받기용: 이 호실의 보충 설명을 보충 행동으로 찾는 표. 행동은 부르는 쪽이 이미 보이는 범위로 걸렀으므로 여기서는 거르지 않는다. */
  @Transactional(readOnly = true)
  public Descriptions descriptions(UUID roomRecordId) {
    Map<Key, String> byAction = new HashMap<>();
    for (Supplement row : supplements.findByRoomRecordId(roomRecordId)) {
      byAction.put(new Key(targetOf(row), row.getCreatedAt()), row.getDescription());
    }
    return new Descriptions(byAction);
  }

  /** 보충 행동 → 그때 덧붙인 설명. */
  public static final class Descriptions {

    private final Map<Key, String> byAction;

    private Descriptions(Map<Key, String> byAction) {
      this.byAction = byAction;
    }

    /**
     * 보충 행동이면 그때 덧붙인 설명(사진만이면 null), 아니면 행동의 {@code reason} 그대로. 보충 한 줄은 행동과 같은 대상·같은 시각에
     * 남는다({@code SupplementWriter}, 한 대상에 7일에 한 번이라 겹치지 않음).
     */
    public String reasonOf(ActionEntry entry) {
      if (!SUPPLEMENT_ACTIONS.contains(entry.type()) || entry.target() == null) {
        return entry.reason();
      }
      return byAction.get(new Key(entry.target().id(), entry.createdAt()));
    }
  }

  private record Key(UUID targetId, Instant at) {}

  private static UUID targetOf(Supplement row) {
    if (row.getRepairCaseId() != null) {
      return row.getRepairCaseId();
    }
    if (row.getPaymentId() != null) {
      return row.getPaymentId();
    }
    return row.getInspectionItemId();
  }

  private static SupplementView view(Supplement row) {
    return new SupplementView(row.getSide(), row.getDescription(), row.getCreatedAt());
  }
}
