package com.chilsuitjo.back.room.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 03 6-2 다시 동의 대상: 그 호실에서 내가 남긴 마지막 공유 동의의 판이 지금 판이 아니고 공유 중일 때. */
class ShareReconsentTest {

  private static final String NOW = "2026-12-03";

  @Test
  void 마지막_동의가_옛_판이면_다시_묻는다() {
    assertThat(ShareReconsent.needed(PartyStatus.CONNECTED, List.of(consent(1, "v1")), NOW))
        .isTrue();
  }

  @Test
  void 마지막_동의가_지금_판이면_묻지_않는다_순서는_room_seq로_본다() {
    assertThat(
            ShareReconsent.needed(
                PartyStatus.CONNECTED, List.of(consent(5, NOW), consent(2, "v1")), NOW))
        .isFalse();
    assertThat(
            ShareReconsent.needed(
                PartyStatus.CONNECTED, List.of(consent(2, NOW), consent(5, "v1")), NOW))
        .isTrue();
  }

  @Test
  void 동의_기록이_없거나_공유_중이_아니면_묻지_않는다() {
    assertThat(ShareReconsent.needed(PartyStatus.CONNECTED, List.of(), NOW)).isFalse();
    assertThat(ShareReconsent.needed(PartyStatus.CONNECTED, null, NOW)).isFalse();
    for (PartyStatus status : PartyStatus.values()) {
      if (status != PartyStatus.CONNECTED) {
        assertThat(ShareReconsent.needed(status, List.of(consent(1, "v1")), NOW)).isFalse();
      }
    }
  }

  @Test
  void 공유_동의가_아닌_행동은_보지_않는다() {
    ActionEntry resume =
        new ActionEntry(
            null,
            null,
            9,
            ActionType.RESUME_SHARING,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            Map.of(),
            Instant.EPOCH);
    assertThat(ShareReconsent.needed(PartyStatus.CONNECTED, List.of(consent(1, NOW), resume), NOW))
        .isFalse();
  }

  private static ActionEntry consent(long seq, String version) {
    return new ActionEntry(
        null,
        null,
        seq,
        ActionType.SHARE_CONSENT,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        Map.of("consentVersion", version),
        Instant.EPOCH);
  }
}
