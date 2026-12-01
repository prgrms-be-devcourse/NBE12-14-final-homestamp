package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * DB 연결이 둘뿐일 때 같은 호실 요청 둘이 겹쳐도 멈추지 않는지(#275). 지금은 멈춘다: 요청 1이 호실을 잠근 채 연결 하나를 쥐고, 요청 2가 남은 연결로 호실
 * 잠금을 기다리는데, 요청 1의 확인 줄({@code REQUIRES_NEW})이 세 번째 연결을 기다리다 {@code connection-timeout}에 걸린다. 준비를
 * 트랜잭션 밖으로 옮기면 통과한다.
 *
 * <p>연결 수·순서를 맞추려고 문자 작업자를 끈다. 요청 2가 연결을 잡고 잠금을 기다리게 할 때만 짧게 기다린다(잠금 대기는 밖에서 볼 연결이 없다).
 */
@SpringBootTest(
    properties = {
      "photo.service=jpa",
      "spring.datasource.hikari.maximum-pool-size=2",
      "spring.datasource.hikari.minimum-idle=2",
      "spring.datasource.hikari.connection-timeout=1000",
      "app.outbox.worker.enabled=false"
    })
@AutoConfigureMockMvc
class PhotoAttachSmallPoolTest extends PhotoAttachTestSupport {

  @Autowired private MockMvc mvc;

  @Test
  void 연결이_둘뿐이어도_같은_호실_요청_둘이_멈추지_않는다() throws Exception {
    UUID otherPart = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part (id, room_record_id, zone, name, sort_order, created_at, version)
        VALUES (?, ?, '거실', '바닥', 1, CURRENT_TIMESTAMP, 0)
        """,
        otherPart,
        room);
    Upload upload = upload();
    CountDownLatch checking = new CountDownLatch(1);
    CountDownLatch proceed = new CountDownLatch(1);
    store.onCall((op, key) -> {
      if (op.equals("HEAD") && checking.getCount() > 0) {
        checking.countDown();
        proceed.await(10, TimeUnit.SECONDS);
      }
    });

    CompletableFuture<MvcResult> first =
        CompletableFuture.supplyAsync(() ->
            perform(() ->
                mvc.perform(
                        post("/api/rooms/{id}/repair-cases", room)
                            .with(loginAs(tenant))
                            .header("Idempotency-Key", "first")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(
                                "{\"roomPartId\":\""
                                    + part
                                    + "\",\"title\":\"누수\",\"uploadTickets\":[\""
                                    + upload.ticket()
                                    + "\"]}"))
                    .andReturn()));
    CompletableFuture<MvcResult> second;
    try {
      assertThat(checking.await(5, TimeUnit.SECONDS)).isTrue();
      second =
          CompletableFuture.supplyAsync(() ->
              perform(() ->
                  mvc.perform(
                          post("/api/rooms/{id}/parts/{partId}/hide", room, otherPart)
                              .with(loginAs(landlord))
                              .header("Idempotency-Key", "hide-" + UUID.randomUUID()))
                      .andReturn()));
      // 요청 2가 두 번째 연결을 잡고 호실 잠금을 기다릴 때까지
      Thread.sleep(500);
    } finally {
      proceed.countDown();
    }

    assertThat(first.get(10, TimeUnit.SECONDS).getResponse().getStatus())
        .as("사진을 붙인 하자 등록")
        .isEqualTo(201);
    assertThat(second.get(10, TimeUnit.SECONDS).getResponse().getStatus())
        .as("같은 호실 집주인의 부위 숨기기")
        .isEqualTo(200);
  }

  @FunctionalInterface
  interface Call {
    MvcResult run() throws Exception;
  }

  private static MvcResult perform(Call call) {
    try {
      return call.run();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
