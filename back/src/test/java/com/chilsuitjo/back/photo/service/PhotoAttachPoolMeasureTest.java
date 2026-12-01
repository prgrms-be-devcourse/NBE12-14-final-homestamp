package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.photo.service.PhotoMeasureSupport.elapsedMs;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * #275 로컬 측정 ②: 서로 다른 호실에서 사진을 붙인 하자 등록이 동시에 N건 들어올 때 DB 연결 풀이 버티는지.
 *
 * <p>풀은 운영과 같은 Hikari 기본값(10개, 연결 대기 30초)이다. 고치기 전 등록은 연결 하나를 쥔 채 S3를 부르고, 복사 전에 확인 줄({@code
 * REQUIRES_NEW})로 연결을 하나 더 받는다. 그래서 동시에 들어온 등록이 풀을 다 잡으면 서로 두 번째 연결을 기다리며 멈출 수 있다. S3 지연은 실측 p50,
 * 사진 5장이다.
 *
 * <p>연결 수를 흐리지 않게 문자 작업자를 끈다. {@code PHOTO_MEASURE=true}일 때만 돈다.
 */
@SpringBootTest(properties = {"photo.service=jpa", "app.outbox.worker.enabled=false"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "PHOTO_MEASURE", matches = "true")
class PhotoAttachPoolMeasureTest extends PhotoAttachTestSupport {

  private static final int[] CONCURRENT = {5, 9, 10, 15};
  private static final int PHOTOS = 5;

  @Autowired private MockMvc mvc;

  /** 등록 한 건을 보낼 호실과 그 사진. */
  private record Seat(UUID room, UUID tenant, UUID part, List<Upload> uploads) {}

  @Test
  void 다른_호실의_사진_등록이_동시에_들어올_때() throws Exception {
    S3Delay delay = S3Delay.MEASURED_P50;
    Report report = new Report("photo-attach-pool", "다른 호실 사진 등록 동시 N건과 연결 풀(로컬, #275)");
    report.add(
        "풀 10개(Hikari 기본, 운영과 같음), 연결 대기 30초, %s, 사진 %d장. 시간은 ms".formatted(delay.name(), PHOTOS));
    for (int count : CONCURRENT) {
      List<Seat> seats = seats(count);
      store.onCall((op, key) -> Thread.sleep(delay.of(op, key)));

      CountDownLatch go = new CountDownLatch(1);
      List<Future<long[]>> sent = new ArrayList<>();
      long started;
      try (ExecutorService pool = Executors.newFixedThreadPool(count)) {
        for (Seat seat : seats) {
          sent.add(
              pool.submit(() -> {
                go.await();
                long begin = System.nanoTime();
                MvcResult result = register(seat);
                return new long[] {elapsedMs(begin), result.getResponse().getStatus()};
              }));
        }
        started = System.nanoTime();
        go.countDown();
        long[] ms = new long[count];
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < count; i++) {
          long[] one = sent.get(i).get(120, TimeUnit.SECONDS);
          ms[i] = one[0];
          statuses.add((int) one[1]);
        }
        report.add("");
        report.add("## 동시 %d건".formatted(count));
        report.add("한 건      " + summary(ms) + "  응답 " + counts(statuses));
        report.add("전부 끝남  %dms".formatted(elapsedMs(started)));
      }
    }
    report.save();
    assertThat(report).isNotNull();
  }

  /** 호실 {@code count}개를 만들고 각 호실 세입자의 사진을 올려 둔다. 호실을 만들 때 메모리 S3를 비우므로 사진은 다 만든 뒤에 올린다. */
  private List<Seat> seats(int count) {
    List<UUID[]> rooms = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      createsRoomWithRepairCase();
      rooms.add(new UUID[] {room, tenant, part});
    }
    List<Seat> seats = new ArrayList<>();
    for (UUID[] r : rooms) {
      List<Upload> uploads =
          IntStream.range(0, PHOTOS)
              .mapToObj(i -> {
                byte[] original = TestJpegs.redrawn();
                byte[] thumb = TestJpegs.redrawn();
                Upload upload =
                    signed(signer, r[0], r[1], original, thumb, NOW.plusSeconds(12 * 3600));
                store.put(upload.pendingOriginal(), original);
                store.put(upload.pendingThumb(), thumb);
                return upload;
              })
              .toList();
      seats.add(new Seat(r[0], r[1], r[2], uploads));
    }
    return seats;
  }

  private MvcResult register(Seat seat) throws Exception {
    String tickets =
        seat.uploads().stream().map(u -> "\"" + u.ticket() + "\"").collect(Collectors.joining(","));
    return mvc.perform(
            post("/api/rooms/{id}/repair-cases", seat.room())
                .with(loginAs(seat.tenant()))
                .header("Idempotency-Key", "pool-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + seat.part()
                        + "\",\"title\":\"누수\",\"uploadTickets\":["
                        + tickets
                        + "]}"))
        .andReturn();
  }

  private static String counts(List<Integer> statuses) {
    Map<Integer, Long> byStatus =
        statuses.stream()
            .collect(Collectors.groupingBy(s -> s, TreeMap::new, Collectors.counting()));
    return byStatus.entrySet().stream()
        .map(e -> e.getKey() + "×" + e.getValue())
        .collect(Collectors.joining(" "));
  }
}
