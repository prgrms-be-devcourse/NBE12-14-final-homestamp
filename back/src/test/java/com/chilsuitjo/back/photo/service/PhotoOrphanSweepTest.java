package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.PhotoFiles;
import com.chilsuitjo.back.notification.service.OrphanCheckWorker;
import com.chilsuitjo.back.notification.service.OrphanCheckWorker.Result;
import com.chilsuitjo.back.notification.service.OrphanCheckWorkerAccess;
import com.chilsuitjo.back.photo.repository.PhotoRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 고아 사진 파일 확인(OPS-2, 05 불변식 17, #554)을 실제 사진 붙이기·DB·D 작업자({@link OrphanCheckWorker})와 photo
 * 구현({@link PhotoOrphans})으로 끝까지 돌린다. 지켜야 하는 것은 하나다: <b>카드가 있는 파일은 남고, 카드 없는 정식 파일은 확인 시각 뒤
 * 지워진다</b>.
 *
 * <p>붙이기의 시계는 {@code NOW}로 고정이라 확인 줄은 {@code NOW + 1시간}에 돈다. 작업자와 구현은 손으로 옮기는 시계({@link
 * SettableClock})를 쓴다. 다른 붙이기 시험이 남긴 확인 줄도 같은 시각에 돌 수 있어 시험마다 확인 줄을 비우고 시작한다(시험은 JVM마다 DB가 따로이고 차례로
 * 돈다).
 */
@AutoConfigureMockMvc
@Tag("invariant-17")
class PhotoOrphanSweepTest extends PhotoAttachTestSupport {

  /** 확인 줄이 도는 시각 바로 뒤. */
  private static final Instant DUE = NOW.plus(ORPHAN_CHECK_AFTER).plusSeconds(1);

  @Autowired private MockMvc mvc;
  @Autowired private OrphanCheckWorker worker;
  @Autowired private OrphanCheckOutbox checks;
  @Autowired private PhotoRepository photoRepository;

  @Value("${app.outbox.recovery.stale-after:10m}")
  private Duration staleAfter;

  private SettableClock clock;
  private PhotoOrphans orphans;

  @BeforeEach
  void startsWithoutOtherChecks() {
    jdbc.update("DELETE FROM state.outbox WHERE kind = 'ORPHAN_CHECK'");
    clock = new SettableClock(DUE);
    orphans = new PhotoOrphans(photoRepository, store, clock, staleAfter);
  }

  @AfterEach
  void clearsBackoff() {
    OrphanCheckWorkerAccess.clearStoreBackoff(worker);
  }

  @Test
  void OPS_2a_복사_뒤_카드_저장_전에_멈추면_한_시간_뒤_그_파일이_지워진다() {
    Upload upload = stoppedAfterCopy();

    clock.set(NOW.plus(ORPHAN_CHECK_AFTER).minusSeconds(1));
    assertThat(sweep()).isEqualTo(new Result(0, 0, 0, 0));
    assertThat(store.exists(upload.photosOriginal())).isTrue();

    clock.set(DUE);
    assertThat(sweep()).isEqualTo(new Result(1, 0, 0, 0));
    assertThat(store.exists(upload.photosOriginal())).isFalse();
    assertThat(store.exists(upload.photosThumb())).isFalse();
    assertThat(status(upload)).isEqualTo("DONE");
  }

  @Test
  void 카드가_붙은_키는_확인_줄이_남아_있어도_지우지_않는다() {
    Upload upload = upload();
    attach(upload);
    // 정상 흐름에서는 카드 저장이 줄을 지운다. 줄이 남은 경우(방어)를 만든다
    checks.schedule(
        List.of(new PhotoFiles(upload.photosOriginal(), upload.photosThumb())), NOW, NOW);

    assertThat(sweep()).isEqualTo(new Result(0, 1, 0, 0));

    assertThat(store.exists(upload.photosOriginal())).isTrue();
    assertThat(store.exists(upload.photosThumb())).isTrue();
    assertThat(photoCount()).isOne();
    assertThat(status(upload)).isEqualTo("DONE");
  }

  // ---- #687: 사진 준비를 트랜잭션 밖으로 옮겨 생긴 경로 ----

  @Test
  void 겹친_제출에서_진_시도의_복사본만_지우고_이긴_사진의_파일은_남긴다() throws Exception {
    Upload upload = upload();
    CountDownLatch copying = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicBoolean firstCopy = new AtomicBoolean(true);
    store.onCall((op, key) -> {
      if (op.equals("COPY") && key.equals(upload.pendingOriginal()) && firstCopy.getAndSet(false)) {
        copying.countDown();
        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
      }
      // 이긴 쪽 커밋 뒤에도 pending 파일이 남아 늦은 쪽이 끝까지 복사하게 한다
      if (op.equals("DELETE") && key.startsWith("pending/")) {
        throw new IllegalStateException("임시 파일 삭제 실패");
      }
    });

    var late = CompletableFuture.supplyAsync(() -> register("late", upload));
    try {
      assertThat(copying.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(register("winner", upload).getResponse().getStatus()).isEqualTo(201);
    } finally {
      release.countDown();
    }
    assertThat(late.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(422);

    Map<String, Object> winner = photoRows().getFirst();
    List<String> kept =
        List.of((String) winner.get("original_key"), (String) winner.get("thumb_key"));
    assertThat(photoKeys()).hasSize(4).containsAll(kept);

    assertThat(sweep()).isEqualTo(new Result(1, 0, 0, 0));

    assertThat(photoKeys()).containsExactlyInAnyOrderElementsOf(kept);
    assertThat(photoCount()).isOne();
  }

  @Test
  void 준비한_뒤_거절된_시도의_복사본을_지운다() throws Exception {
    Upload upload = upload();
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    MvcResult settled = register("settled", upload);
    assertThat(settled.getResponse().getStatus()).isEqualTo(409);
    assertThat(settled.getResponse().getContentAsString()).contains("\"SETTLED\"");
    assertThat(photoKeys()).hasSize(2);

    assertThat(sweep()).isEqualTo(new Result(1, 0, 0, 0));

    assertThat(photoKeys()).isEmpty();
    assertThat(photoCount()).isZero();
  }

  @Test
  void 원본만_복사된_시도도_원본을_지우고_끝낸다() throws Exception {
    Upload upload = upload();
    store.onCall((op, key) -> {
      if (op.equals("COPY") && key.equals(upload.pendingThumb())) {
        throw new IllegalStateException("S3 연결 끊김");
      }
    });

    MvcResult failed = register("thumb-fails", upload);
    assertThat(failed.getResponse().getStatus()).isNotEqualTo(201);
    assertThat(photoKeys()).singleElement().asString().endsWith("/original.jpg");

    assertThat(sweep()).isEqualTo(new Result(1, 0, 0, 0));

    assertThat(photoKeys()).isEmpty();
    assertThat(photoCount()).isZero();
  }

  // ---- 실패·멈춤: 지우는 중으로 남았다가 stale-after 뒤 다시 ----

  @Test
  void 지우기가_실패하면_지우는_중으로_남고_stale_after_뒤_다시_지운다() {
    Upload upload = stoppedAfterCopy();
    AtomicBoolean failOnce = new AtomicBoolean(true);
    store.onCall((op, key) -> {
      if (op.equals("DELETE") && key.equals(upload.photosOriginal()) && failOnce.getAndSet(false)) {
        throw new IllegalStateException("S3 연결 끊김");
      }
    });

    assertThat(sweep()).isEqualTo(new Result(0, 0, 0, 1));
    assertThat(status(upload)).isEqualTo("SENDING");
    assertThat(store.exists(upload.photosOriginal())).isTrue();

    // 대기로 되돌리지 않으므로 stale-after 전에는 다시 꺼내지 않는다
    OrphanCheckWorkerAccess.clearStoreBackoff(worker);
    clock.set(DUE.plus(staleAfter).minusSeconds(1));
    assertThat(sweep()).isEqualTo(new Result(0, 0, 0, 0));

    clock.set(DUE.plus(staleAfter).plusSeconds(1));
    assertThat(sweep()).isEqualTo(new Result(1, 0, 0, 0));
    assertThat(store.exists(upload.photosOriginal())).isFalse();
    assertThat(store.exists(upload.photosThumb())).isFalse();
    assertThat(status(upload)).isEqualTo("DONE");
  }

  @Test
  void 원본을_지우는_동안_절반이_지나면_썸네일을_남기고_다시_꺼내_마저_지운다() {
    Upload upload = stoppedAfterCopy();
    AtomicBoolean slowOnce = new AtomicBoolean(true);
    store.onCall((op, key) -> {
      if (op.equals("DELETE") && key.equals(upload.photosOriginal()) && slowOnce.getAndSet(false)) {
        clock.advance(staleAfter.dividedBy(2));
      }
    });

    assertThat(sweep()).isEqualTo(new Result(0, 0, 1, 0));
    assertThat(status(upload)).isEqualTo("SENDING");
    assertThat(store.exists(upload.photosOriginal())).isFalse();
    assertThat(store.exists(upload.photosThumb())).isTrue();

    OrphanCheckWorkerAccess.clearStoreBackoff(worker);
    clock.set(DUE.plus(staleAfter).plusSeconds(1));
    assertThat(sweep()).isEqualTo(new Result(1, 0, 0, 0));
    assertThat(store.exists(upload.photosThumb())).isFalse();
    assertThat(status(upload)).isEqualTo("DONE");
  }

  // ---- OPS-2b: 확인 작업과 같은 사진의 재등록이 겹쳐도 카드가 가리키는 파일은 지워지지 않는다 ----

  @Test
  void OPS_2b_작업자가_지우는_중이면_재등록은_거절되고_카드_없는_파일만_지워진다() throws Exception {
    Upload upload = stoppedAfterCopy();
    CountDownLatch deleting = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    store.onCall((op, key) -> {
      if (op.equals("DELETE") && key.equals(upload.photosOriginal())) {
        deleting.countDown();
        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
      }
    });

    var sweeping = CompletableFuture.supplyAsync(this::sweep);
    try {
      assertThat(deleting.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(status(upload)).isEqualTo("SENDING");
      // 같은 키로 다시 복사하면 지우는 중인 작업자가 그 파일을 지운다: 복사 전에 거절한다
      long copiesBefore = store.count("COPY");
      assertRejected(() -> attach(upload), ErrorCode.PHOTO_CHECK_FAILED, 0);
      assertThat(store.count("COPY")).isEqualTo(copiesBefore);
    } finally {
      release.countDown();
    }

    assertThat(sweeping.get(10, TimeUnit.SECONDS)).isEqualTo(new Result(1, 0, 0, 0));
    assertThat(photoCount()).isZero();
    assertThat(store.exists(upload.photosOriginal())).isFalse();
    assertThat(store.exists(upload.photosThumb())).isFalse();
    assertThat(status(upload)).isEqualTo("DONE");
  }

  @Test
  void OPS_2b_작업자보다_재등록이_먼저_끝나면_카드와_파일이_모두_남는다() {
    Upload upload = stoppedAfterCopy();

    assertThat(attach(upload)).hasSize(1);
    assertThat(checkRow(upload)).as("카드 저장이 확인 줄을 지운다").isNull();

    assertThat(sweep()).isEqualTo(new Result(0, 0, 0, 0));
    assertThat(photoCount()).isOne();
    assertThat(store.exists(upload.photosOriginal())).isTrue();
    assertThat(store.exists(upload.photosThumb())).isTrue();
  }

  @Test
  void 재등록이_지우기가_끝난_뒤면_다시_복사해_카드와_파일이_모두_남는다() {
    Upload upload = stoppedAfterCopy();
    assertThat(sweep()).isEqualTo(new Result(1, 0, 0, 0));
    assertThat(status(upload)).isEqualTo("DONE");

    // 끝난 줄은 재등록이 대기로 되살리고, pending 파일에서 다시 복사한다
    assertThat(attach(upload)).hasSize(1);

    assertThat(photoCount()).isOne();
    assertThat(store.exists(upload.photosOriginal())).isTrue();
    assertThat(store.exists(upload.photosThumb())).isTrue();
    assertThat(checkRow(upload)).isNull();
  }

  // ---- 도우미 ----

  /** 복사까지 하고 카드 저장 전에 멈춘 붙이기. 정식 파일 두 개와 대기 확인 줄이 남는다. */
  private Upload stoppedAfterCopy() {
    Upload upload = upload();
    assertThatThrownBy(() ->
            transaction.executeWithoutResult(status -> {
              lockRoom();
              photos.attach(command(List.of(upload)));
              throw new IllegalStateException("서버가 멈췄다");
            }))
        .hasMessage("서버가 멈췄다");
    assertThat(store.exists(upload.photosOriginal())).isTrue();
    assertThat(store.exists(upload.photosThumb())).isTrue();
    assertThat(status(upload)).isEqualTo("PENDING");
    return upload;
  }

  private Result sweep() {
    return OrphanCheckWorkerAccess.runOnce(worker, orphans, clock::instant);
  }

  private String status(Upload upload) {
    Map<String, Object> row = checkRow(upload);
    return row == null ? null : (String) row.get("status");
  }

  private List<String> photoKeys() {
    return store.keys().stream().filter(key -> key.startsWith("photos/")).toList();
  }

  /** 하자 등록(사진 준비를 트랜잭션 밖에서 하는 길, #687). */
  private MvcResult register(String key, Upload... uploads) {
    String tickets =
        List.of(uploads).stream()
            .map(upload -> "\"" + upload.ticket() + "\"")
            .collect(Collectors.joining(","));
    try {
      return mvc.perform(
              post("/api/rooms/{id}/repair-cases", room)
                  .with(loginAs(tenant))
                  .header("Idempotency-Key", key)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      "{\"roomPartId\":\""
                          + part
                          + "\",\"title\":\"누수\",\"uploadTickets\":["
                          + tickets
                          + "]}"))
          .andReturn();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
