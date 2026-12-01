package com.chilsuitjo.back.photo.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.global.error.ErrorCode;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * 사진들의 검사·복사를 동시에 하는지(04 5-1 "등록 처리는 가상 스레드로 사진들을 동시에", #275). 동시에 해도 지켜야 할 것도 함께 본다: 여러 장이 실패하면
 * 목록에서 가장 앞의 사진 번호(06 4-10), 모든 사진이 검사를 통과한 뒤에야 복사(04 5-1 "모든 사진 검사 → 모두 조건부 복사").
 *
 * <p>시간을 재지 않고 latch로 순서를 맞춘다(#223 {@code doesNotHoldTheQuotaRowWhileSigningForms}와 같은 방식). 지금은 사진을
 * 한 장씩 검사해서 첫 테스트가 실패한다. #275에서 동시 검사로 바꾸면 통과한다.
 */
class PhotoAttachConcurrencyTest extends PhotoAttachTestSupport {

  @Test
  void 사진들의_파일_검사를_동시에_시작한다() {
    // 다섯 장의 첫 S3 호출(원본 HEAD)이 모두 들어와야 풀린다. 한 장씩이면 1장째가 나머지를 기다리다 2초를 넘긴다
    int photos = 5;
    CountDownLatch arrived = new CountDownLatch(photos);
    AtomicBoolean concurrent = new AtomicBoolean(true);
    store.onCall((op, key) -> {
      if (op.equals("HEAD") && key.endsWith("/original.jpg")) {
        arrived.countDown();
        if (concurrent.get() && !arrived.await(2, TimeUnit.SECONDS)) {
          concurrent.set(false);
        }
      }
    });

    attach(command(IntStream.range(0, photos).mapToObj(i -> upload()).toList()));

    assertThat(concurrent).as("다섯 장의 원본 HEAD가 동시에 들어왔다").isTrue();
  }

  @Test
  void 뒤_사진이_먼저_실패해도_목록에서_가장_앞의_사진_번호를_준다() {
    // 동시에 돌리면 3번이 먼저 끝난다. "먼저 끝난 실패"를 고르면 3이 나온다(06 4-10은 "목록에서 가장 앞")
    Upload slowGps = upload(TestJpegs.withGps(), TestJpegs.redrawn());
    Upload fastGps = upload(TestJpegs.withGps(), TestJpegs.redrawn());
    CountDownLatch fastChecked = new CountDownLatch(1);
    store.onCall((op, key) -> {
      if (op.equals("READ") && key.equals(fastGps.pendingOriginal())) {
        fastChecked.countDown();
      }
      if (op.equals("READ") && key.equals(slowGps.pendingOriginal())) {
        fastChecked.await(1, TimeUnit.SECONDS);
      }
    });

    assertRejected(
        () -> attach(upload(), slowGps, upload(), fastGps), ErrorCode.PHOTO_CHECK_FAILED, 1);
  }

  @Test
  void 모든_사진이_검사를_통과한_뒤에야_복사를_시작한다() {
    // 동시에 돌리면 검사를 먼저 끝낸 사진부터 복사하고 싶어진다. 한 장이라도 실패하면 아무것도 복사하지 않아야 한다
    Upload slowGps = upload(TestJpegs.withGps(), TestJpegs.redrawn());
    store.onCall((op, key) -> {
      if (op.equals("READ") && key.equals(slowGps.pendingOriginal())) {
        Thread.sleep(300);
      }
    });

    assertRejected(() -> attach(upload(), upload(), slowGps), ErrorCode.PHOTO_CHECK_FAILED, 2);
    assertThat(store.count("COPY")).isZero();
  }
}
