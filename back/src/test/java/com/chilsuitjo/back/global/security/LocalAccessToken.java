package com.chilsuitjo.back.global.security;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 로컬 서버에서 로그인이 필요한 API를 부를 때 쓰는 액세스 토큰을 만든다: {@code ./gradlew localAccessToken --args=<회원
 * UUID>}(docs/setup.md 7장). 로그인 API가 생기면 그것을 쓴다.
 *
 * <p>부하 시험 준비(infra/load)처럼 여러 회원이 필요하면 UUID를 여러 개 주거나 {@code --file=<경로>}(한 줄에 UUID 하나)로 준다. 받은
 * 순서대로 한 줄에 토큰 하나를 찍는다. Gradle을 회원마다 띄우지 않으려고 둔다(한 번에 약 3초).
 *
 * <p>test 소스에 두어 운영 jar에 들어가지 않는다. local·test 고정 키({@link SecurityTestSupport#TEST_ACCESS_KEY})로
 * 서명하므로, 그 키를 쓰지 않는 운영 서버는 이 토큰을 받지 않는다. 회원이 DB에 있는지는 보지 않는다.
 */
public final class LocalAccessToken {

  /** 로컬에서 하루 동안 다시 만들지 않고 쓸 수 있게. */
  static final Duration TTL = Duration.ofHours(24);

  private LocalAccessToken() {}

  public static void main(String[] args) {
    List<String> raw;
    try {
      raw = memberIds(args);
    } catch (IOException e) {
      System.err.println("회원 UUID 파일을 읽지 못했어요: " + e.getMessage());
      System.exit(2);
      return;
    }
    if (raw.isEmpty()) {
      System.err.println(
          "사용법: ./gradlew localAccessToken --args=<회원 UUID>[ <회원 UUID>...] 또는 --args=--file=<경로>");
      System.exit(2);
    }
    List<UUID> members = new ArrayList<>();
    for (String value : raw) {
      try {
        members.add(UUID.fromString(value));
      } catch (IllegalArgumentException e) {
        System.err.println("회원 UUID가 아니에요: " + value);
        System.exit(2);
        return;
      }
    }
    Instant now = Instant.now();
    members.forEach(memberId -> System.out.println(issue(memberId, now)));
  }

  /** 인자의 UUID들. {@code --file=<경로>}는 그 파일의 빈 줄이 아닌 줄들로 바꾼다. */
  static List<String> memberIds(String[] args) throws IOException {
    List<String> ids = new ArrayList<>();
    for (String arg : args) {
      if (arg.startsWith("--file=")) {
        Files.readAllLines(Path.of(arg.substring("--file=".length()))).stream()
            .map(String::strip)
            .filter(line -> !line.isEmpty())
            .forEach(ids::add);
      } else if (!arg.isBlank()) {
        ids.add(arg.strip());
      }
    }
    return ids;
  }

  /** {@code now}부터 {@link #TTL} 동안 쓰는 토큰. 묶음 ID는 새로 만든다(로그아웃해도 폐기할 리프레시 토큰이 없다). */
  static String issue(UUID memberId, Instant now) {
    return AccessTokens.encode(
        AccessTokens.encoder(AccessTokens.secretKey(SecurityTestSupport.TEST_ACCESS_KEY)),
        memberId,
        UUID.randomUUID(),
        now,
        now.plus(TTL));
  }
}
