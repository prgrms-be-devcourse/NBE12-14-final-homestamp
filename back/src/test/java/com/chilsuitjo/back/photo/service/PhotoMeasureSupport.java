package com.chilsuitjo.back.photo.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * #275 로컬 측정의 공통 도구: 메모리 S3에 넣을 지연과 결과 기록.
 *
 * <p>측정은 오래 걸려 CI에서 돌지 않게 {@code PHOTO_MEASURE=true}일 때만 돈다. 결과는 판마다 {@code
 * ~/homestamp-measurements/<이름>/날짜-시각-<PHOTO_MEASURE_LABEL>.txt}에 새로 쌓는다(저장소 밖, 덮어쓰지 않음).
 */
final class PhotoMeasureSupport {

  private PhotoMeasureSupport() {}

  /**
   * S3 호출마다 넣을 지연(ms). 실측 두 개는 개인 버킷 30판 측정(2026-11-30 21:03, 맥에서 ap-northeast-2)의 p50·p95, 나머지 둘은
   * S3가 느린 경우를 가정한 값이다.
   */
  record S3Delay(String name, int head, int read, int copyOriginal, int copyThumb) {

    static final List<S3Delay> PROFILES =
        List.of(
            new S3Delay("실측 p50", 21, 54, 119, 64),
            new S3Delay("실측 p95", 34, 145, 194, 139),
            new S3Delay("가정 200ms", 200, 200, 200, 200),
            new S3Delay("가정 500ms", 500, 500, 500, 500));

    static final S3Delay MEASURED_P50 = PROFILES.getFirst();

    /** {@link RecordingPhotoObjectStore}의 호출 이름과 키로 고른다. 커밋 뒤 pending/ 지우기는 HEAD만큼으로 둔다. */
    int of(String op, String key) {
      return switch (op) {
        case "HEAD", "DELETE" -> head;
        case "READ" -> read;
        case "COPY" -> key.endsWith("/original.jpg") ? copyOriginal : copyThumb;
        default -> 0;
      };
    }

    /** 사진 한 장의 S3 몫(검사 4번 + 복사 2번). */
    int perPhoto() {
      return head * 2 + read * 2 + copyOriginal + copyThumb;
    }
  }

  /** 측정 결과 한 벌. 줄을 모았다가 {@link #save()}로 새 파일에 쓴다. */
  static final class Report {

    private final String dir;
    private final List<String> lines = new ArrayList<>();

    Report(String dir, String title) {
      this.dir = dir;
      lines.add("# " + title);
      lines.add("잰 때 " + LocalDateTime.now() + ", 기준 커밋 " + commit() + ", 라벨 " + label());
    }

    void add(String line) {
      lines.add(line);
    }

    void save() throws IOException {
      Path folder = Path.of(System.getProperty("user.home"), "homestamp-measurements", dir);
      Files.createDirectories(folder);
      String name =
          DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now())
              + "-"
              + label()
              + ".txt";
      Files.write(folder.resolve(name), lines);
      lines.forEach(System.out::println);
    }

    private static String label() {
      String label = System.getenv("PHOTO_MEASURE_LABEL");
      return label == null || label.isBlank() ? "측정" : label;
    }

    private static String commit() {
      try {
        Process git = new ProcessBuilder("git", "rev-parse", "--short", "HEAD").start();
        String hash = new String(git.getInputStream().readAllBytes()).strip();
        git.waitFor();
        return hash.isEmpty() ? "모름" : hash;
      } catch (IOException | InterruptedException e) {
        return "모름";
      }
    }
  }

  /** {@code p50 / p95 / 최대} 한 줄. 판이 적으면 p95는 최댓값에 가깝다. */
  static String summary(long[] ms) {
    long[] sorted = ms.clone();
    Arrays.sort(sorted);
    return "p50 %5d  p95 %5d  최대 %5d"
        .formatted(
            sorted[sorted.length / 2],
            sorted[(int) Math.ceil(sorted.length * 0.95) - 1],
            sorted[sorted.length - 1]);
  }

  static int intEnv(String name, int fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : Integer.parseInt(value);
  }

  static long elapsedMs(long startedNanos) {
    return (System.nanoTime() - startedNanos) / 1_000_000;
  }
}
