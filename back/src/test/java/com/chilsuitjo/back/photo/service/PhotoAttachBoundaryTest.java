package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.notification.service.ErasedPhotoFiles;
import com.chilsuitjo.back.notification.service.S3DeleteWorker;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 사진 검사·복사를 pipeline 트랜잭션 밖 준비 단계로 옮기는지(#275). 지금은 S3를 부르는 동안 호실 잠금을 쥐어서 첫 테스트가 실패한다. 옮긴 뒤에도 깨지면 안
 * 되는 것도 함께 본다: 준비한 뒤 행동이 거절돼도 복사한 파일마다 확인 줄이 있어야 한다(05 불변식 17).
 *
 * <p>시간을 재지 않고 latch로 순서를 맞춘다(#223 {@code doesNotHoldTheQuotaRowWhileSigningForms}와 같은 방식).
 */
@AutoConfigureMockMvc
@Import(PhotoAttachBoundaryTest.DeleteFiles.class)
class PhotoAttachBoundaryTest extends PhotoAttachTestSupport {

  @Autowired private MockMvc mvc;
  @Autowired private S3DeleteWorker deleteWorker;

  @TestConfiguration(proxyBeanMethods = false)
  static class DeleteFiles {
    @Bean
    ErasedPhotoFiles erasedPhotoFiles(RecordingPhotoObjectStore store) {
      return new ObjectStoreErasedPhotoFiles(store);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ",\"uploadTickets\":null"})
  void 증빙_사진을_생략해도_지불을_등록한다(String tickets) throws Exception {
    mvc.perform(
            post("/api/repair-cases/{id}/payments", repairCase)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "no-evidence")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"payer":{"kind":"TENANT"},"payee":{"kind":"VENDOR"},"amount":82000,"paidOn":"2026-11-26"%s}
                    """
                        .formatted(tickets)))
        .andExpect(status().isCreated());
    assertThat(store.calls()).isEmpty();
  }

  @Test
  void 이미_성공한_멱등_키는_새_표가_와도_S3를_부르지_않는다() throws Exception {
    String first =
        register("same", upload())
            .run()
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Upload retry = upload();
    int before = store.calls().size();
    store.onCall((op, key) -> {
      throw new IllegalStateException("S3 연결 끊김");
    });

    String replay =
        register("same", retry)
            .run()
            .andExpect(status().isCreated())
            .andExpect(header().string("Idempotent-Replayed", "true"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(replay).isEqualTo(first);
    assertThat(store.calls()).hasSize(before);
  }

  @Test
  void 겹친_제출의_늦은_복사가_삭제된_사진의_키를_되살리지_않는다() throws Exception {
    Upload upload = upload();
    CountDownLatch copying = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicBoolean firstCopy = new AtomicBoolean(true);
    store.onCall((op, key) -> {
      if (op.equals("COPY") && key.equals(upload.pendingOriginal()) && firstCopy.getAndSet(false)) {
        copying.countDown();
        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
      }
      if (op.equals("DELETE") && key.startsWith("pending/")) {
        throw new IllegalStateException("임시 파일 삭제 실패");
      }
    });

    var late = CompletableFuture.supplyAsync(() -> perform(register("late", upload)));
    String original;
    String thumb;
    try {
      assertThat(copying.await(5, TimeUnit.SECONDS)).isTrue();
      register("winner", upload).run().andExpect(status().isCreated());
      var photo = photoRows().getFirst();
      original = (String) photo.get("original_key");
      thumb = (String) photo.get("thumb_key");
      mvc.perform(
              post("/api/photos/{id}/erase", photo.get("id"))
                  .with(loginAs(tenant))
                  .header("Idempotency-Key", "erase-winner"))
          .andExpect(status().isOk());
      // 지우기는 앞 행동 + 1µs에 남고 그 시각으로 삭제를 예약한다(#799). 멈춘 시계를 옮겨야 작업자가 집는다
      photoClock.advance(Duration.ofSeconds(1));
      assertThat(deleteWorker.runOnce().deleted()).isPositive();
      assertThat(store.keys()).doesNotContain(original, thumb);
    } finally {
      release.countDown();
    }

    assertThat(late.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(422);
    assertThat(store.keys()).doesNotContain(original, thumb);
    assertThat(photoCount()).isOne();
    assertThat(orphanKeys()).hasSize(1);
  }

  @Test
  void 같은_표를_반대_순서로_준비해도_고아_파일_확인_줄을_공유하지_않는다() throws Exception {
    Upload first = upload();
    Upload second = upload();
    CountDownLatch copying = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    store.onCall((op, key) -> {
      if (op.equals("COPY") && key.equals(first.pendingOriginal())) {
        copying.countDown();
        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
      }
    });

    var forward = CompletableFuture.supplyAsync(() -> perform(register("forward", first, second)));
    var reverse = CompletableFuture.supplyAsync(() -> perform(register("reverse", second, first)));
    try {
      assertThat(copying.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(orphanKeys()).hasSize(4);
    } finally {
      release.countDown();
    }

    assertThat(List.of(forward.get(10, TimeUnit.SECONDS), reverse.get(10, TimeUnit.SECONDS)))
        .extracting(result -> result.getResponse().getStatus())
        .containsExactlyInAnyOrder(201, 422);
    assertThat(photoCount()).isEqualTo(2);
    assertThat(orphanKeys()).hasSize(2);
  }

  @Test
  void 기존_경로로_확정한_표도_S3를_부르기_전에_거절한다() throws Exception {
    Upload upload = upload();
    attach(upload);
    int before = store.calls().size();

    register("legacy-ticket", upload)
        .run()
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("UPLOAD_TICKET_INVALID"));

    assertThat(store.calls()).hasSize(before);
    assertThat(photoCount()).isOne();
  }

  @Test
  void 사진을_복사하는_동안_같은_호실_상대의_행동이_기다리지_않는다() throws Exception {
    UUID otherPart = otherPart();
    CountDownLatch copying = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    store.onCall((op, key) -> {
      if (op.equals("COPY") && copying.getCount() > 0) {
        copying.countDown();
        release.await(10, TimeUnit.SECONDS);
      }
    });

    CompletableFuture<MvcResult> registering =
        CompletableFuture.supplyAsync(() -> perform(register("slow-copy", upload())));
    try {
      assertThat(copying.await(5, TimeUnit.SECONDS)).isTrue();
      // 지금은 하자 등록이 호실 행(FOR UPDATE)을 쥔 채 S3를 기다려 집주인의 부위 숨기기도 기다린다
      CompletableFuture<MvcResult> landlordAction =
          CompletableFuture.supplyAsync(() ->
              perform(() ->
                  mvc.perform(
                      post("/api/rooms/{id}/parts/{partId}/hide", room, otherPart)
                          .with(loginAs(landlord))
                          .header("Idempotency-Key", "hide-" + UUID.randomUUID()))));
      assertThat(landlordAction).succeedsWithin(Duration.ofSeconds(2));
      assertThat(landlordAction.get().getResponse().getStatus()).isEqualTo(200);
    } finally {
      release.countDown();
    }
    assertThat(registering.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
  }

  @Test
  void 준비한_뒤_행동이_거절돼도_복사한_파일마다_확인_줄이_있다() throws Exception {
    // 트랜잭션 밖에서 먼저 복사하면 호실 단위 거절(SETTLED)보다 복사가 앞선다. 그래도 카드 없는 파일은 확인 줄이 지워야 한다(불변식 17)
    Upload upload = upload();
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    register("settled", upload)
        .run()
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SETTLED"));

    List<String> copied = store.keys().stream().filter(key -> key.startsWith("photos/")).toList();
    assertThat(copied).hasSize(2);
    for (String key : copied) {
      if (key.endsWith("/original.jpg")) {
        assertThat(
                jdbc.queryForObject(
                    "SELECT count(*) FROM state.outbox WHERE dedupe_key = ?",
                    Integer.class,
                    "orphan-check:" + key))
            .as("확인 줄: " + key)
            .isOne();
      }
    }
    assertThat(photoCount()).isZero();
  }

  @FunctionalInterface
  interface Request {
    org.springframework.test.web.servlet.ResultActions run() throws Exception;
  }

  private List<String> orphanKeys() {
    return jdbc.queryForList(
        "SELECT dedupe_key FROM state.outbox WHERE dedupe_key LIKE ?",
        String.class,
        "orphan-check:photos/" + room + "/%");
  }

  private Request register(String key, Upload... uploads) {
    String tickets =
        List.of(uploads).stream()
            .map(upload -> "\"" + upload.ticket() + "\"")
            .collect(Collectors.joining(","));
    return () ->
        mvc.perform(
            post("/api/rooms/{id}/repair-cases", room)
                .with(loginAs(tenant))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + part
                        + "\",\"title\":\"누수\",\"uploadTickets\":["
                        + tickets
                        + "]}"));
  }

  private static MvcResult perform(Request request) {
    try {
      return request.run().andReturn();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private UUID otherPart() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part (id, room_record_id, zone, name, sort_order, created_at, version)
        VALUES (?, ?, '거실', '바닥', 1, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room);
    return id;
  }
}
