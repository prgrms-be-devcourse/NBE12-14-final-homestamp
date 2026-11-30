package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
class PhotoAttachBoundaryTest extends PhotoAttachTestSupport {

  @Autowired private MockMvc mvc;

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

  private Request register(String key, Upload upload) {
    return () ->
        mvc.perform(
            post("/api/rooms/{id}/repair-cases", room)
                .with(loginAs(tenant))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + part
                        + "\",\"title\":\"누수\",\"uploadTickets\":[\""
                        + upload.ticket()
                        + "\"]}"));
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
