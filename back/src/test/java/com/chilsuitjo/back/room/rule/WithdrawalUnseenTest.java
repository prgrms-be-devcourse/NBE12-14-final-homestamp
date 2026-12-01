package com.chilsuitjo.back.room.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.SavedState;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 탈퇴하면 지워지는 "공유를 그만둔 동안 남긴 기록"(06 KEEP-4e·4g·4i·4j, #314 7311473259·7313832422, #775 ②와 같은 규칙). */
class WithdrawalUnseenTest {

  private static final Instant STOPPED = Instant.parse("2026-11-20T00:00:00Z");

  @Test
  void 그만둔_뒤_새_하자_진행_상황_사진_추가를_센다() {
    UUID newCase = UUID.randomUUID();
    UUID shownCase = UUID.randomUUID();
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.REGISTER, PartySide.TENANT, after(1), newCase, List.of()),
            entry(ActionType.ADD_PHOTO, PartySide.TENANT, after(2), newCase, List.of(photo())),
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(3), shownCase, List.of()),
            entry(ActionType.ADD_PHOTO, PartySide.TENANT, after(4), shownCase, List.of(photo())));

    WithdrawalUnseen unseen = WithdrawalUnseen.of(actions, PartySide.TENANT, STOPPED);

    assertThat(unseen.records()).isEqualTo(4);
    // 새 수리 건은 ①이 통째로, 전에 보인 건에 남긴 것은 ②가 지운다
    assertThat(unseen.newCaseActions())
        .extracting(ActionEntry::type)
        .containsExactly(ActionType.REGISTER, ActionType.ADD_PHOTO);
    assertThat(unseen.partialItems())
        .extracting(ActionEntry::type)
        .containsExactly(ActionType.NOTE_PROGRESS, ActionType.ADD_PHOTO);
  }

  @Test
  void 그만두기_전_상대_기록_세지_않는_행동과_공유_중이면_없다() {
    UUID shownCase = UUID.randomUUID();
    List<ActionEntry> actions =
        List.of(
            entry(
                ActionType.NOTE_PROGRESS,
                PartySide.TENANT,
                STOPPED.minusSeconds(1),
                shownCase,
                List.of()),
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, STOPPED, shownCase, List.of()),
            entry(ActionType.NOTE_PROGRESS, PartySide.LANDLORD, after(1), shownCase, List.of()),
            entry(ActionType.CONFIRM_LIVING, PartySide.TENANT, after(2), null, List.of()),
            entry(ActionType.REQUEST_END, PartySide.TENANT, after(3), null, List.of()));

    assertThat(WithdrawalUnseen.of(actions, PartySide.TENANT, STOPPED).records()).isZero();
    assertThat(WithdrawalUnseen.of(actions, PartySide.TENANT, null).records()).isZero();
  }

  @Test
  void 새_수리_건에_지운_사진이_하나라도_있으면_그_건은_통째로_남긴다() {
    // ① V37 KEPT_REFERENCED와 같은 판단. 누가 지웠든(운영 명령 지우기 포함) 같다(#314 7313832422 2번)
    UUID newCase = UUID.randomUUID();
    UUID erased = UUID.randomUUID();
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.REGISTER, PartySide.TENANT, after(1), newCase, List.of()),
            entry(ActionType.ADD_PHOTO, PartySide.TENANT, after(2), newCase, List.of(erased)),
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(3), newCase, List.of()),
            erase(erased, null, after(4)));

    WithdrawalUnseen unseen = WithdrawalUnseen.of(actions, PartySide.TENANT, STOPPED);

    assertThat(unseen.records()).isZero();
    assertThat(unseen.newCaseActions()).isEmpty();
  }

  @Test
  void 전에_보인_건의_진행_상황은_지운_사진이_붙은_것만_남긴다() {
    UUID shownCase = UUID.randomUUID();
    UUID erased = UUID.randomUUID();
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(1), shownCase, List.of(erased)),
            entry(
                ActionType.NOTE_PROGRESS, PartySide.TENANT, after(2), shownCase, List.of(photo())),
            erase(erased, PartySide.TENANT, after(3)));

    WithdrawalUnseen unseen = WithdrawalUnseen.of(actions, PartySide.TENANT, STOPPED);

    assertThat(unseen.records()).isEqualTo(1);
    assertThat(unseen.partialItems())
        .singleElement()
        .satisfies(entry -> assertThat(entry.createdAt()).isEqualTo(after(2)));
  }

  @Test
  void 다시_공유했다가_또_그만뒀으면_지금_중단_뒤만_센다() {
    UUID shownCase = UUID.randomUUID();
    Instant secondStop = after(10);
    List<ActionEntry> actions =
        List.of(
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(1), shownCase, List.of()),
            entry(ActionType.NOTE_PROGRESS, PartySide.TENANT, after(11), shownCase, List.of()));

    assertThat(WithdrawalUnseen.of(actions, PartySide.TENANT, secondStop).records()).isEqualTo(1);
  }

  private static Instant after(long seconds) {
    return STOPPED.plusSeconds(seconds);
  }

  private static UUID photo() {
    return UUID.randomUUID();
  }

  private static ActionEntry entry(
      ActionType type, PartySide side, Instant at, UUID caseId, List<UUID> photoIds) {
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
        caseId == null ? null : ActionTarget.repairCase(caseId),
        null,
        null,
        null,
        photos.isEmpty() ? Map.of() : Map.of(SavedState.PHOTOS, photos),
        at);
  }

  /** 사진 지우기. 측이 없으면 서버·운영 명령의 지우기다. */
  private static ActionEntry erase(UUID photoId, PartySide side, Instant at) {
    return new ActionEntry(
        UUID.randomUUID(),
        null,
        0,
        ActionType.ERASE_PHOTO,
        side,
        side == null ? "server" : "member",
        "k-" + UUID.randomUUID(),
        null,
        ActionTarget.of(com.chilsuitjo.back.global.common.TargetKind.PHOTO, photoId),
        null,
        null,
        null,
        Map.of(),
        at);
  }
}
