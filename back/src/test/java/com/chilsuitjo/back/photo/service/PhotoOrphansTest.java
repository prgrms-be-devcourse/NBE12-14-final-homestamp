package com.chilsuitjo.back.photo.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.DueCheck;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.PhotoFiles;
import com.chilsuitjo.back.notification.service.OrphanPhotoFiles.Swept;
import com.chilsuitjo.back.photo.repository.PhotoRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 고아 사진 파일 한 쌍을 확인하고 지운다(OPS-2, #554). 카드는 원본 키로 한 번 보고, 키마다 지우기 직전에 시계를 다시 읽어 가져간 시각부터 {@code
 * stale-after}의 절반이 지났으면 멈춘다(#541 리뷰).
 */
class PhotoOrphansTest {

  private static final Instant TAKEN_AT = Instant.parse("2026-11-26T04:00:01.000001Z");
  private static final Duration STALE_AFTER = Duration.ofMinutes(10);
  private static final Duration HALF = STALE_AFTER.dividedBy(2);
  private static final String ORIGINAL = "photos/room/upload/attempt-a/original.jpg";
  private static final String THUMB = "photos/room/upload/attempt-a/thumb.jpg";

  private final PhotoRepository photos = mock(PhotoRepository.class);
  private final RecordingPhotoObjectStore store = new RecordingPhotoObjectStore();
  private final SettableClock clock = new SettableClock(TAKEN_AT);
  private final PhotoOrphans orphans = new PhotoOrphans(photos, store, clock, STALE_AFTER);

  @Test
  void 원본_키를_가리키는_카드가_있으면_지우지_않고_KEPT() {
    putBoth();
    when(photos.existsByOriginalKey(ORIGINAL)).thenReturn(true);

    assertThat(orphans.sweep(claimed(ORIGINAL, THUMB))).isEqualTo(Swept.KEPT);

    assertThat(store.count("DELETE")).isZero();
    assertThat(store.exists(ORIGINAL)).isTrue();
    assertThat(store.exists(THUMB)).isTrue();
  }

  @Test
  void 카드가_없으면_원본을_먼저_썸네일을_그다음_지우고_DELETED() {
    putBoth();

    assertThat(orphans.sweep(claimed(ORIGINAL, THUMB))).isEqualTo(Swept.DELETED);

    assertThat(store.calls()).containsExactly("DELETE " + ORIGINAL, "DELETE " + THUMB);
    assertThat(store.keys()).isEmpty();
  }

  @Test
  void 원본만_복사돼_썸네일이_없어도_DELETED() {
    store.put(ORIGINAL, TestJpegs.redrawn());

    assertThat(orphans.sweep(claimed(ORIGINAL, THUMB))).isEqualTo(Swept.DELETED);

    assertThat(store.keys()).isEmpty();
  }

  @Test
  void 절반_바로_전까지는_지운다() {
    putBoth();
    clock.set(TAKEN_AT.plus(HALF).minus(1, ChronoUnit.MICROS));

    assertThat(orphans.sweep(claimed(ORIGINAL, THUMB))).isEqualTo(Swept.DELETED);
    assertThat(store.keys()).isEmpty();
  }

  @Test
  void 가져간_뒤_이미_절반이_지났으면_하나도_지우지_않고_STOPPED() {
    putBoth();
    clock.set(TAKEN_AT.plus(HALF));

    assertThat(orphans.sweep(claimed(ORIGINAL, THUMB))).isEqualTo(Swept.STOPPED);

    assertThat(store.count("DELETE")).isZero();
  }

  @Test
  void 첫_키를_지우는_동안_절반이_지나면_썸네일은_지우지_않고_STOPPED() {
    putBoth();
    // 원본 삭제가 오래 걸렸다: 시각을 sweep 시작 때 한 번만 읽으면 썸네일까지 지운다
    store.onCall((op, key) -> {
      if (op.equals("DELETE") && key.equals(ORIGINAL)) {
        clock.advance(HALF);
      }
    });

    assertThat(orphans.sweep(claimed(ORIGINAL, THUMB))).isEqualTo(Swept.STOPPED);

    assertThat(store.exists(ORIGINAL)).isFalse();
    assertThat(store.exists(THUMB)).isTrue();
  }

  @Test
  void 원본을_지우지_못하면_예외를_그대로_던지고_썸네일은_지우지_않는다() {
    putBoth();
    store.onCall((op, key) -> {
      if (op.equals("DELETE") && key.equals(ORIGINAL)) {
        throw new IllegalStateException("S3 연결 끊김");
      }
    });

    assertThatThrownBy(() -> orphans.sweep(claimed(ORIGINAL, THUMB))).hasMessage("S3 연결 끊김");

    assertThat(store.exists(THUMB)).isTrue();
  }

  @Test
  void 사진_폴더_밖의_키는_카드를_보기도_전에_거절한다() {
    store.put("pending/room/upload/original.jpg", TestJpegs.redrawn());

    assertThatThrownBy(() -> orphans.sweep(claimed("pending/room/upload/original.jpg", THUMB)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> orphans.sweep(claimed(ORIGINAL, "audit/deletions/x.json")))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(store.count("DELETE")).isZero();
  }

  private void putBoth() {
    store.put(ORIGINAL, TestJpegs.redrawn());
    store.put(THUMB, TestJpegs.redrawn());
  }

  private static DueCheck claimed(String originalKey, String thumbKey) {
    return new DueCheck(UUID.randomUUID(), new PhotoFiles(originalKey, thumbKey), TAKEN_AT);
  }
}
