package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.photo.service.PhotoMeasureSupport.elapsedMs;
import static com.chilsuitjo.back.photo.service.PhotoMeasureSupport.intEnv;
import static com.chilsuitjo.back.photo.service.PhotoMeasureSupport.summary;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.chilsuitjo.back.photo.service.PhotoMeasureSupport.Report;
import com.chilsuitjo.back.photo.service.PhotoMeasureSupport.S3Delay;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * #275 로컬 측정 ①: 세입자가 사진을 붙여 하자를 등록하는 동안, 같은 호실 집주인의 요청(부위 숨기기)이 얼마나 기다리고 어떻게 끝나는지.
 *
 * <p>실제 API·DB(Testcontainers)에 메모리 S3를 쓰고, S3 호출마다 {@link S3Delay}만큼 늦춘다. 등록의 첫 S3 호출이 시작된 순간 집주인이
 * 요청을 보낸다. 고치기 전에는 등록이 호실 잠금을 쥔 채 S3를 부르므로 집주인은 등록이 끝날 때까지 기다리거나, 잠금 대기 상한({@code
 * app.db.lock-timeout} 3초)을 넘기면 503 {@code TRY_AGAIN}을 받는다.
 *
 * <p>{@code PHOTO_MEASURE=true}일 때만 돈다. 판 수는 {@code PHOTO_MEASURE_ROUNDS}(기본 3).
 */
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PHOTO_MEASURE", matches = "true")
class PhotoAttachWaitMeasureTest extends PhotoAttachTestSupport {

  private static final int ROUNDS = intEnv("PHOTO_MEASURE_ROUNDS", 3);
  private static final int[] PHOTO_COUNTS = {5, 10};

  @Autowired private MockMvc mvc;

  @Test
  void 사진을_붙이는_동안_같은_호실_상대의_요청() throws Exception {
    Report report = new Report("photo-attach-wait", "사진 붙이는 동안 같은 호실 상대 요청(로컬, #275)");
    report.add("판 %d번. 시간은 ms. 상대 요청은 등록의 첫 S3 호출이 시작된 뒤 보냄".formatted(ROUNDS));
    for (S3Delay delay : S3Delay.PROFILES) {
      for (int photos : PHOTO_COUNTS) {
        long[] registerMs = new long[ROUNDS];
        long[] otherMs = new long[ROUNDS];
        List<Integer> registerStatus = new ArrayList<>();
        List<Integer> otherStatus = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
          Round result = round(delay, photos);
          registerMs[round] = result.registerMs();
          otherMs[round] = result.otherMs();
          registerStatus.add(result.registerStatus());
          otherStatus.add(result.otherStatus());
        }
        report.add("");
        report.add(
            "## %s, %d장 (사진 한 장 S3 몫 %dms)".formatted(delay.name(), photos, delay.perPhoto()));
        report.add("하자 등록   " + summary(registerMs) + "  응답 " + counts(registerStatus));
        report.add("상대 요청   " + summary(otherMs) + "  응답 " + counts(otherStatus));
      }
    }
    report.save();
    assertThat(report).isNotNull();
  }

  private record Round(long registerMs, int registerStatus, long otherMs, int otherStatus) {}

  private Round round(S3Delay delay, int photos) throws Exception {
    store.reset();
    List<Upload> uploads = IntStream.range(0, photos).mapToObj(i -> upload()).toList();
    UUID otherPart = otherPart();
    CountDownLatch s3Started = new CountDownLatch(1);
    store.onCall((op, key) -> {
      s3Started.countDown();
      Thread.sleep(delay.of(op, key));
    });

    long started = System.nanoTime();
    CompletableFuture<long[]> registering =
        CompletableFuture.supplyAsync(() -> {
          MvcResult result = perform(register(uploads));
          return new long[] {elapsedMs(started), result.getResponse().getStatus()};
        });
    assertThat(s3Started.await(10, TimeUnit.SECONDS)).as("등록의 첫 S3 호출").isTrue();
    long otherStarted = System.nanoTime();
    MvcResult other = perform(hide(otherPart));
    long otherMs = elapsedMs(otherStarted);
    long[] registered = registering.get(120, TimeUnit.SECONDS);
    return new Round(registered[0], (int) registered[1], otherMs, other.getResponse().getStatus());
  }

  private static String counts(List<Integer> statuses) {
    Map<Integer, Long> byStatus =
        statuses.stream()
            .collect(Collectors.groupingBy(s -> s, TreeMap::new, Collectors.counting()));
    return byStatus.entrySet().stream()
        .map(e -> e.getKey() + "×" + e.getValue())
        .collect(Collectors.joining(" "));
  }

  @FunctionalInterface
  interface Request {
    org.springframework.test.web.servlet.ResultActions run() throws Exception;
  }

  private Request register(List<Upload> uploads) {
    String tickets =
        uploads.stream().map(u -> "\"" + u.ticket() + "\"").collect(Collectors.joining(","));
    return () ->
        mvc.perform(
            post("/api/rooms/{id}/repair-cases", room)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "measure-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + part
                        + "\",\"title\":\"누수\",\"uploadTickets\":["
                        + tickets
                        + "]}"));
  }

  private Request hide(UUID partId) {
    return () ->
        mvc.perform(
            post("/api/rooms/{id}/parts/{partId}/hide", room, partId)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "hide-" + UUID.randomUUID()));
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
        VALUES (?, ?, '거실', '바닥',
          (SELECT COALESCE(max(sort_order), 0) + 1 FROM state.room_part WHERE room_record_id = ?),
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        room);
    return id;
  }
}
