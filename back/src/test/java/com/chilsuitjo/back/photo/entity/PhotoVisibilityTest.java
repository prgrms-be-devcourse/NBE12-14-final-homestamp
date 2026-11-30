package com.chilsuitjo.back.photo.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.chilsuitjo.back.photo.rule.EraseReason;
import com.chilsuitjo.back.photo.rule.PhotoPresentation;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PhotoVisibilityTest {
  private static final UUID PHOTO_ID = UUID.randomUUID();
  private static final UUID ROOM_ID = UUID.randomUUID();
  private static final Instant CREATED_AT = Instant.parse("2026-11-20T00:00:00Z");

  @ParameterizedTest
  @MethodSource("missingRequiredFields")
  void 필수값이_null이면_생성을_거절한다(UUID photoId, UUID roomRecordId, Instant createdAt) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PhotoVisibility(photoId, roomRecordId, createdAt));
  }

  private static Stream<Arguments> missingRequiredFields() {
    return Stream.of(
        Arguments.of(null, ROOM_ID, CREATED_AT),
        Arguments.of(PHOTO_ID, null, CREATED_AT),
        Arguments.of(PHOTO_ID, ROOM_ID, null));
  }

  @Test
  void 새_공개_상태는_숨기지_않고_표시와_삭제도_비운_채로_시작한다() {
    PhotoVisibility visibility = new PhotoVisibility(PHOTO_ID, ROOM_ID, CREATED_AT);

    assertThat(visibility.getPhotoId()).isEqualTo(PHOTO_ID);
    assertThat(visibility.getRoomRecordId()).isEqualTo(ROOM_ID);
    assertThat(visibility.getCreatedAt()).isEqualTo(CREATED_AT);
    assertThat(visibility.isHiddenOnLink()).isFalse();
    assertThat(visibility.getMarkedWrongAt()).isNull();
    assertThat(visibility.getErasedAt()).isNull();
    assertThat(visibility.getEraseReason()).isNull();
    assertThat(visibility.getVersion()).isNull();
  }

  @Test
  void PHO_5b_지우면_시각과_이유가_함께_채워지고_표시는_그대로다() {
    PhotoVisibility visibility = new PhotoVisibility(PHOTO_ID, ROOM_ID, CREATED_AT);
    visibility.changePresentation(new PhotoPresentation(true, CREATED_AT));
    Instant at = CREATED_AT.plusSeconds(60);

    visibility.erase(at, EraseReason.PRIVACY);

    assertThat(visibility.getErasedAt()).isEqualTo(at);
    assertThat(visibility.getEraseReason()).isEqualTo(EraseReason.PRIVACY);
    assertThat(visibility.presentation()).isEqualTo(new PhotoPresentation(true, CREATED_AT));
  }

  @Test
  void 불변식_16_이미_지운_사진은_다시_지울_수_없다() {
    PhotoVisibility visibility = new PhotoVisibility(PHOTO_ID, ROOM_ID, CREATED_AT);
    Instant first = CREATED_AT.plusSeconds(60);
    visibility.erase(first, EraseReason.PRIVACY);

    assertThatIllegalStateException()
        .isThrownBy(() -> visibility.erase(first.plusSeconds(60), EraseReason.THIRD_PARTY));
    assertThat(visibility.getErasedAt()).isEqualTo(first);
    assertThat(visibility.getEraseReason()).isEqualTo(EraseReason.PRIVACY);
  }

  @Test
  void 지운_시각이나_이유가_없으면_거절한다() {
    PhotoVisibility visibility = new PhotoVisibility(PHOTO_ID, ROOM_ID, CREATED_AT);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> visibility.erase(null, EraseReason.PRIVACY));
    assertThatIllegalArgumentException().isThrownBy(() -> visibility.erase(CREATED_AT, null));
    assertThat(visibility.getErasedAt()).isNull();
  }

  @Test
  void 붙이기_전_시각으로는_지울_수_없다() {
    PhotoVisibility visibility = new PhotoVisibility(PHOTO_ID, ROOM_ID, CREATED_AT);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> visibility.erase(CREATED_AT.minusSeconds(1), EraseReason.PRIVACY));
  }
}
