package com.chilsuitjo.back.room.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** 다시 공유 미리보기 세기(06 CONS-3h, 03 6-2 "다시 공유할 때"). */
class ResumePreviewTest {

  private static final Instant STOPPED = Instant.parse("2026-11-20T00:00:00Z");

  @Test
  void 그만둔_뒤_내가_남긴_새_하자_진행_상황_사진을_센다() {
    UUID kept = UUID.randomUUID();
    UUID erased = UUID.randomUUID();
    UUID added = UUID.randomUUID();
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.REGISTER, PartySide.TENANT, after(1), List.of(kept, erased)),
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(2), List.of()),
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(3), List.of()),
            entry(ActionType.ADD_PHOTO, PartySide.TENANT, after(4), List.of(added)),
            erase(erased, after(5)));

    ResumePreview preview = ResumePreview.count(actions, PartySide.TENANT, STOPPED);

    assertThat(preview.newRepairCases()).isEqualTo(1);
    assertThat(preview.progressNotes()).isEqualTo(2);
    assertThat(preview.photos()).isEqualTo(2); // 지운 사진은 빼고 센다
    assertThat(preview.recordCount()).isEqualTo(4);
    assertThat(preview.since()).isEqualTo(STOPPED);
  }

  @Test
  void 그만두기_전_기록_상대_기록_세지_않는_행동은_빼고_그만둔_시각과_같은_행동도_뺀다() {
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, STOPPED.minusSeconds(60), List.of()),
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, STOPPED, List.of()),
            entry(ActionType.REGISTER, PartySide.LANDLORD, after(1), List.of(UUID.randomUUID())),
            entry(ActionType.CONFIRM_LIVING, PartySide.TENANT, after(2), List.of()),
            entry(ActionType.REQUEST_END, PartySide.TENANT, after(3), List.of()));

    ResumePreview preview = ResumePreview.count(actions, PartySide.TENANT, STOPPED);

    assertThat(preview)
        .extracting(
            ResumePreview::newRepairCases,
            ResumePreview::progressNotes,
            ResumePreview::photos,
            ResumePreview::recordCount)
        .containsExactly(0, 0, 0, 0);
  }

  @Test
  void 사진을_지워도_기록_수는_줄지_않는다() {
    // 미리보기 뒤 새 기록 하나 + 사진 하나 지움이 같은 합으로 보이지 않게(CONS-3h)
    UUID photo = UUID.randomUUID();
    List<ActionEntry> before =
        List.of(entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(1), List.of(photo)));
    List<ActionEntry> after =
        List.of(
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(1), List.of(photo)),
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(2), List.of()),
            erase(photo, after(3)));

    assertThat(ResumePreview.count(before, PartySide.TENANT, STOPPED).recordCount()).isEqualTo(1);
    assertThat(ResumePreview.count(after, PartySide.TENANT, STOPPED).recordCount()).isEqualTo(2);
  }

  @Test
  void 그만둔_사람에게_허용된_행동은_모두_세거나_세지_않는다고_분류돼_있다() {
    // 허용 목록에 새 행동이 생기면 미리보기에 넣을지 함께 정하게 한다
    Set<ActionType> allowed =
        Arrays.stream(ActionType.values())
            .filter(type -> type.allows(ActionType.Allow.WHILE_SHARING_STOPPED))
            .collect(Collectors.toCollection(() -> EnumSet.noneOf(ActionType.class)));
    Set<ActionType> classified = new HashSet<>(ResumePreview.COUNTED);
    classified.addAll(ResumePreview.NOT_COUNTED);

    assertThat(classified).isEqualTo(allowed);
  }

  private static Instant after(long minutes) {
    return STOPPED.plusSeconds(minutes * 60);
  }

  private static ActionEntry entry(
      ActionType type, PartySide side, Instant at, List<UUID> photoIds) {
    List<Map<String, Object>> photos =
        photoIds.stream()
            .map(id ->
                Map.<String, Object>of(
                    "photoId", id.toString(), "originalSha256", "a".repeat(64), "sortOrder", 0))
            .toList();
    return new ActionEntry(
        UUID.randomUUID(),
        null,
        0,
        type,
        side,
        "member",
        "k-" + UUID.randomUUID(),
        null,
        null,
        null,
        null,
        null,
        photos.isEmpty() ? Map.of() : Map.of(SavedState.PHOTOS, photos),
        at);
  }

  private static ActionEntry erase(UUID photoId, Instant at) {
    return new ActionEntry(
        UUID.randomUUID(),
        null,
        0,
        ActionType.ERASE_PHOTO,
        PartySide.TENANT,
        "member",
        "k-" + UUID.randomUUID(),
        null,
        ActionTarget.photo(photoId),
        null,
        null,
        null,
        Map.of(),
        at);
  }
}
