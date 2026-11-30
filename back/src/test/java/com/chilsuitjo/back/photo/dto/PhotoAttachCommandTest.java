package com.chilsuitjo.back.photo.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.photo.rule.PhotoStage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PhotoAttachCommandTest {

  private static final Instant AT = Instant.parse("2026-11-30T03:00:00Z");
  private static final UUID ORIGINAL = UUID.randomUUID();

  @Test
  void 보통_사진_생성자는_원본이_없다() {
    var six = new PhotoAttachCommand(null, null, PhotoStage.BEFORE, List.of("t"), null, AT);
    var seven =
        new PhotoAttachCommand(null, null, PhotoStage.BEFORE, List.of("t"), null, AT, false);

    assertThat(six.redactedFromPhotoId()).isNull();
    assertThat(six.released()).isTrue();
    assertThat(seven.redactedFromPhotoId()).isNull();
  }

  @Test
  void PHO_5d_가린_사본은_한_장이고_한도를_세지_않는다() {
    var copy =
        PhotoAttachCommand.redactedCopy(null, null, PhotoStage.BEFORE, "t", AT, true, ORIGINAL);

    assertThat(copy.uploadTickets()).containsExactly("t");
    assertThat(copy.quota()).isEqualTo(PhotoQuota.none());
    assertThat(copy.redactedFromPhotoId()).isEqualTo(ORIGINAL);
  }

  @Test
  void PHO_5d_가린_사본의_공개_상태는_원본을_따른다() {
    assertThat(
            PhotoAttachCommand.redactedCopy(null, null, PhotoStage.BEFORE, "t", AT, true, ORIGINAL)
                .released())
        .isTrue();
    assertThat(
            PhotoAttachCommand.redactedCopy(null, null, PhotoStage.BEFORE, "t", AT, false, ORIGINAL)
                .released())
        .isFalse();
  }

  @Test
  void 가린_사본에_표가_두_장이면_만들_수_없다() {
    assertThatThrownBy(() ->
            new PhotoAttachCommand(
                null, null, PhotoStage.BEFORE, List.of("a", "b"), null, AT, true, ORIGINAL))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 가린_사본에는_원본이_있어야_한다() {
    assertThatThrownBy(
            () ->
                PhotoAttachCommand.redactedCopy(
                    null, null, PhotoStage.BEFORE, "t", AT, true, null))
        .isInstanceOf(NullPointerException.class);
  }
}
