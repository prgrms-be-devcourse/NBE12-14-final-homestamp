package com.chilsuitjo.back.photo.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.photo.rule.PhotoContentRules;
import com.chilsuitjo.back.photo.rule.PhotoUploadFileRules;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;

/**
 * #275 첫 단계: 사진 붙이기가 부르는 S3 호출의 실제 지연을 개인 버킷에서 잰다. 로컬 측정(지연을 넣은 메모리 S3)에 넣을 지연 값의 근거이고, 동시 검사의 효과를
 * 부풀리지 않으려고 10장을 차례로·동시에 한 값도 함께 잰다.
 *
 * <p>{@code PHOTO_S3_BUCKET}과 AWS 자격 증명이 있을 때만 돈다. 결과는 판마다 {@code
 * ~/homestamp-measurements/photo-s3-latency/날짜-시각.txt}에 새로 쌓고(덮어쓰지 않음), 마지막 결과는 {@code
 * build/reports/photo-s3-latency.txt}에도 둔다. 올린 시험 파일은 끝나면 지운다(못 지운 {@code pending/}은 하루 뒤 수명 주기 규칙이
 * 지운다).
 *
 * <p>호출은 {@link S3PhotoObjectStore}로 해서 {@code JpaPhotoService.attach}와 같은 요청(체크섬 모드 HeadObject,
 * ETag 조건 범위 GetObject, ETag 조건 CopyObject)을 보낸다. 파일 내용은 지연과 상관없어 무작위 바이트를 쓴다.
 */
@EnabledIfEnvironmentVariable(named = "PHOTO_S3_BUCKET", matches = "\\S+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PhotoS3LatencyS3Test {

  /** 사진 한 장 크기. 휴대폰 원본(앱이 줄이기 전 최대 10MB, 보통 2~4MB)과 썸네일. 바꾸려면 환경변수로. */
  private static final int ORIGINAL_BYTES = intEnv("PHOTO_LATENCY_ORIGINAL_BYTES", 3 * 1024 * 1024);

  private static final int THUMB_BYTES = intEnv("PHOTO_LATENCY_THUMB_BYTES", 100 * 1024);

  /** 한 번에 붙일 수 있는 최대 장수(06 PHO-1). 이만큼 올려 두고 5장·10장 판에 쓴다. */
  private static final int PHOTOS = PhotoUploadFileRules.MAX_BATCH;

  /** NFR-PERF-2 "사진 5장 하자 등록 p95 1초 이하"의 장수. */
  private static final int NFR_PHOTOS = 5;

  private static final int WARM_UP = 3;
  private static final int SINGLE_ROUNDS = intEnv("PHOTO_LATENCY_SINGLE_ROUNDS", 20);
  // p95가 최댓값과 같아지지 않게 판을 넉넉히 둔다(30판이면 p95는 29번째 값)
  private static final int BATCH_ROUNDS = intEnv("PHOTO_LATENCY_BATCH_ROUNDS", 30);

  private final String run = "latency-" + UUID.randomUUID();
  private final List<String> keys = new ArrayList<>();
  private final List<String> report = new ArrayList<>();
  private String bucket;
  private S3Client s3;
  private S3PhotoObjectStore store;
  private List<Uploaded> photos;

  /** 올린 한 장. 검사·복사에 필요한 키와 ETag. */
  private record Uploaded(String original, String thumb, String originalETag, String thumbETag) {}

  @BeforeAll
  void upload() throws Exception {
    bucket = System.getenv("PHOTO_S3_BUCKET");
    String region = System.getenv().getOrDefault("PHOTO_S3_REGION", "ap-northeast-2");
    s3 = S3Client.builder().region(Region.of(region)).build();
    store = new S3PhotoObjectStore(s3, bucket);
    photos = new ArrayList<>();
    for (int i = 0; i < PHOTOS; i++) {
      String original = "pending/" + run + "/" + i + "-original.jpg";
      String thumb = "pending/" + run + "/" + i + "-thumb.jpg";
      photos.add(
          new Uploaded(original, thumb, put(original, ORIGINAL_BYTES), put(thumb, THUMB_BYTES)));
      keys.add(copyTarget(i, "original"));
      keys.add(copyTarget(i, "thumb"));
    }
    report.add("# 사진 붙이기 S3 지연(개인 버킷, #275)");
    report.add("잰 때 %s, 리전 %s".formatted(java.time.OffsetDateTime.now(), region));
    report.add(
        "원본 %dB, 썸네일 %dB, 사진 %d장, 처음 %d번은 연결 데우기로 뺌"
            .formatted(ORIGINAL_BYTES, THUMB_BYTES, PHOTOS, WARM_UP));
  }

  @AfterAll
  void cleanUp() throws IOException {
    for (String key : keys) {
      try {
        s3.deleteObject(r -> r.bucket(bucket).key(key));
      } catch (RuntimeException ignored) {
        // pending/은 하루 뒤 수명 주기 규칙이 지운다. photos/에 남으면 run 접두사로 찾아 지운다
      }
    }
    // 판마다 새 파일로 남긴다. build/ 밖이라 clean에도 지워지지 않는다
    Path dir = Path.of(System.getenv().getOrDefault("PHOTO_LATENCY_OUT_DIR", DEFAULT_OUT_DIR));
    Files.createDirectories(dir);
    String name =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()) + ".txt";
    Files.write(dir.resolve(name), report);
    // 마지막 결과를 바로 보는 사본
    Path latest = Path.of("build", "reports", "photo-s3-latency.txt");
    Files.createDirectories(latest.getParent());
    Files.write(latest, report);
    report.forEach(System.out::println);
  }

  /** 결과를 쌓는 곳. 저장소 밖이라 커밋에 섞이지 않는다. {@code PHOTO_LATENCY_OUT_DIR}로 바꾼다. */
  private static final String DEFAULT_OUT_DIR =
      System.getProperty("user.home") + "/homestamp-measurements/photo-s3-latency";

  /** 호출 한 번의 지연: 같은 사진에 같은 요청을 여러 번 보낸다. */
  @Test
  void singleCall() {
    Uploaded photo = photos.getFirst();
    String target = copyTarget(0, "original");
    report.add("");
    report.add("## 호출 한 번(ms, %d번)".formatted(SINGLE_ROUNDS));
    report.add(line("HeadObject(원본)", time(SINGLE_ROUNDS, () -> store.head(photo.original()))));
    report.add(
        line(
            "GetObject 앞 64KB(원본)",
            time(
                SINGLE_ROUNDS,
                () ->
                    store.readStart(
                        photo.original(), photo.originalETag(), PhotoContentRules.CHECK_BYTES))));
    report.add(
        line(
            "CopyObject(원본)",
            time(
                SINGLE_ROUNDS,
                () -> {
                  store.copy(photo.original(), target, photo.originalETag());
                  return null;
                })));
    report.add(
        line(
            "CopyObject(썸네일)",
            time(
                SINGLE_ROUNDS,
                () -> {
                  store.copy(photo.thumb(), copyTarget(0, "thumb"), photo.thumbETag());
                  return null;
                })));
  }

  /**
   * NFR-PERF-2의 5장. 요구사항은 요청 전체 p95 1초 이하인데, 여기 값은 그중 S3 몫만이다(DB·검사 계산·네트워크 왕복은 빠짐). 그래서 이 값이 1초를
   * 넘으면 요청 전체도 넘는다.
   */
  @Test
  void fivePhotos() throws Exception {
    batch(NFR_PHOTOS, " — NFR-PERF-2 기준 장수, S3 몫만");
  }

  /** 한 번에 붙일 수 있는 최대 장수. */
  @Test
  void tenPhotos() throws Exception {
    batch(PHOTOS, " — 한 번에 붙일 수 있는 최대");
  }

  /**
   * {@code count}장 한 번 붙이기의 S3 몫: 사진마다 검사 4번(원본·썸네일 Head+앞 64KB)과 복사 2번. 지금 코드처럼 차례로 한 값과 사진마다 가상
   * 스레드로 동시에 한 값을 같은 판 안에서 번갈아 잰다. 두 경우 모두 구현과 같이 모든 검사를 끝낸 다음에 복사를 시작한다.
   */
  private void batch(int count, String note) throws Exception {
    long[] sequential = new long[BATCH_ROUNDS];
    long[] parallel = new long[BATCH_ROUNDS];
    for (int round = -1; round < BATCH_ROUNDS; round++) {
      long started = System.nanoTime();
      var checked = IntStream.range(0, count).mapToObj(this::inspect).toList();
      for (Checked photo : checked) {
        copy(photo);
      }
      long sequentialMs = elapsedMs(started);

      started = System.nanoTime();
      try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
        var inspections =
            pool.invokeAll(
                IntStream.range(0, count)
                    .<Callable<Checked>>mapToObj(i -> () -> inspect(i))
                    .toList());
        List<Callable<Void>> copies = new ArrayList<>();
        for (Future<Checked> inspection : inspections) {
          Checked photo = inspection.get();
          copies.add(() -> {
            copy(photo);
            return null;
          });
        }
        for (Future<Void> future : pool.invokeAll(copies)) {
          future.get();
        }
      }
      long parallelMs = elapsedMs(started);
      if (round >= 0) { // 첫 판은 연결 데우기
        sequential[round] = sequentialMs;
        parallel[round] = parallelMs;
      }
    }
    report.add("");
    report.add("## %d장 검사+복사(ms, %d판)%s".formatted(count, BATCH_ROUNDS, note));
    report.add(line("검사·복사 각 단계에서 순차 호출", sequential));
    report.add(line("가상 스레드 동시", parallel));
    report.add(
        "1초 넘은 판: 차례로 %d/%d, 동시 %d/%d"
            .formatted(over(sequential, 1000), BATCH_ROUNDS, over(parallel, 1000), BATCH_ROUNDS));
    assertThat(parallel).hasSize(BATCH_ROUNDS);
  }

  private static long over(long[] ms, long limit) {
    return Arrays.stream(ms).filter(value -> value > limit).count();
  }

  private record Checked(int index, Uploaded photo, String originalETag, String thumbETag) {}

  private Checked inspect(int index) {
    Uploaded photo = photos.get(index);
    var original = store.head(photo.original()).orElseThrow();
    store.readStart(photo.original(), original.eTag(), PhotoContentRules.CHECK_BYTES);
    var thumb = store.head(photo.thumb()).orElseThrow();
    store.readStart(photo.thumb(), thumb.eTag(), PhotoContentRules.CHECK_BYTES);
    return new Checked(index, photo, original.eTag(), thumb.eTag());
  }

  private void copy(Checked checked) {
    store.copy(
        checked.photo().original(),
        copyTarget(checked.index(), "original"),
        checked.originalETag());
    store.copy(checked.photo().thumb(), copyTarget(checked.index(), "thumb"), checked.thumbETag());
  }

  private String copyTarget(int index, String kind) {
    return "photos/" + run + "/" + index + "-" + kind + ".jpg";
  }

  private String put(String key, int size) throws Exception {
    byte[] bytes = new byte[size];
    new Random().nextBytes(bytes);
    String sha256 =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
    keys.add(key);
    return s3.putObject(
            r ->
                r.bucket(bucket)
                    .key(key)
                    .contentType("image/jpeg")
                    .checksumAlgorithm(ChecksumAlgorithm.SHA256)
                    .checksumSHA256(sha256),
            RequestBody.fromBytes(bytes))
        .eTag();
  }

  private static long[] time(int rounds, Callable<?> call) {
    long[] ms = new long[rounds];
    for (int i = -WARM_UP; i < rounds; i++) {
      long started = System.nanoTime();
      try {
        call.call();
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
      if (i >= 0) {
        ms[i] = elapsedMs(started);
      }
    }
    return ms;
  }

  private static String line(String name, long[] ms) {
    long[] sorted = ms.clone();
    Arrays.sort(sorted);
    return "%-24s p50 %5d  p95 %5d  최소 %5d  최대 %5d"
        .formatted(
            name,
            sorted[sorted.length / 2],
            sorted[(int) Math.ceil(sorted.length * 0.95) - 1],
            sorted[0],
            sorted[sorted.length - 1]);
  }

  private static long elapsedMs(long startedNanos) {
    return (System.nanoTime() - startedNanos) / 1_000_000;
  }

  private static int intEnv(String name, int fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : Integer.parseInt(value);
  }
}
