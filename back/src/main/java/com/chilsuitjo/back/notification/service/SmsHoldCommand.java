package com.chilsuitjo.back.notification.service;

import java.io.PrintStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 운영자가 전체 신규 문자 보류({@code state.sms_send_hold}, #639)를 손으로 다루는 일회성 명령. 앱과 같은 이미지·같은 DB 설정(prod는
 * SSM)으로 돌리고, 웹·작업자·Migration·JPA·기동 검사를 띄우지 않는다(DB 연결 하나만). 관리자 화면·API는 두지 않는다.
 *
 * <ul>
 *   <li>{@value #STATUS}: 걸린 보류의 ID·이유·시작 시각을 출력한다(없으면 "보류 없음")
 *   <li>{@value #START}: 걸린 보류가 없을 때만 {@code MANUAL} 보류를 시작한다. 이미 걸려 있으면 그 ID만 알린다
 *   <li>{@value #RELEASE}{@code =<보류 ID>}: 그 ID가 <b>지금 걸린</b> 보류일 때만 푼다. 이미 풀렸거나 그 뒤 새 보류가 걸렸으면
 *       아무것도 바꾸지 않는다 (오래된 해제가 새 보류를 풀지 않게). 배포가 끝나고 운영이 정상인 것을 확인한 <b>뒤에</b> 따로 돌린다(새 앱 기동은 보류를 풀지
 *       않음)
 * </ul>
 *
 * <p>{@code --sms-hold}로 시작하는 인자가 하나라도 있으면 앱을 띄우지 않고 이 명령으로 본다. 그 가운데 아는 명령이 정확히 하나가 아니면 DB에 붙기 전에
 * 종료 2다.
 *
 * <p>종료 코드: 0 성공, 3 바꿀 것이 없음(풀 보류가 아님), 2 인자 오류, 1 DB 오류(보류는 그대로 남는다). 번호·비밀값은 다루지 않는다.
 */
public final class SmsHoldCommand {

  public static final String STATUS = "--sms-hold-status";
  public static final String START = "--sms-hold-start";
  public static final String RELEASE = "--sms-hold-release";

  private SmsHoldCommand() {}

  /** 이 접두어로 시작하는 인자가 하나라도 있으면 늘 이 명령이다. 잘못 친 이름이 앱 기동(웹·작업자)으로 넘어가지 않게 한다. */
  static final String PREFIX = "--sms-hold";

  public static boolean isRequested(String[] args) {
    return Arrays.stream(args).anyMatch(a -> a.startsWith(PREFIX));
  }

  public static int execute(String[] args) {
    return run(args, System.out, System.err);
  }

  /**
   * 운영 입구. 인자는 명령 <b>하나만</b> 받는다. {@code --spring.datasource.url=…}·{@code
   * --spring.config.location=…} 같은 인자가 섞이면 다른 DB의 보류를 다루고도 0으로 끝나 운영자가 운영 보류를 다룬 줄 알게 되므로, DB에 붙기
   * 전에 종료 2로 거절한다(#652와 같은 규칙). DB는 앱과 같은 설정(prod는 SSM)에서만 읽는다.
   */
  static int run(String[] args, PrintStream out, PrintStream err) {
    if (args.length != 1) {
      err.println(
          "인자는 명령 하나만 받아요: " + STATUS + ", " + START + ", " + RELEASE + "=<보류 ID> (다른 인자 없이)");
      return 2;
    }
    return compute(args, new String[0], out, err);
  }

  /** 시험만 DB 연결 인자를 더한다({@code extraArgs}). 운영 입구({@link #run})는 늘 빈 배열이다. */
  static int compute(String[] args, String[] extraArgs, PrintStream out, PrintStream err) {
    List<String> commands = Arrays.stream(args).filter(a -> a.startsWith(PREFIX)).toList();
    // 아는 명령 정확히 하나만. 잘못 친 이름(--sms-hold-stat)·띄어 쓴 해제(--sms-hold-release <ID>)·섞인 모르는 인자는 DB에 붙기 전에
    // 멈춘다
    if (commands.size() != 1
        || !(commands.getFirst().equals(STATUS)
            || commands.getFirst().equals(START)
            || commands.getFirst().startsWith(RELEASE + "="))) {
      err.println("명령은 하나만: " + STATUS + ", " + START + ", " + RELEASE + "=<보류 ID>");
      return 2;
    }
    String command = commands.getFirst();
    UUID releaseId = null;
    if (command.startsWith(RELEASE)) {
      try {
        releaseId = UUID.fromString(command.substring((RELEASE + "=").length()));
      } catch (RuntimeException e) {
        err.println(RELEASE + "=<보류 ID>의 ID가 올바르지 않아요(" + STATUS + "로 확인)");
        return 2;
      }
    }
    String[] springArgs = extraArgs;
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(Db.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties("logging.level.root=OFF")
            .run(springArgs)) {
      JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
      if (command.equals(STATUS)) {
        out.println(active(jdbc).map(SmsHoldCommand::describe).orElse("보류 없음"));
        return 0;
      }
      if (command.equals(START)) {
        int started =
            jdbc.update(
                """
                INSERT INTO state.sms_send_hold (id, reason, started_at)
                VALUES (pg_catalog.uuidv7(), 'MANUAL', ?)
                ON CONFLICT ((released_at IS NULL)) WHERE released_at IS NULL DO NOTHING
                """,
                Timestamp.from(Instant.now()));
        Map<String, Object> hold = active(jdbc).orElseThrow();
        out.println((started == 1 ? "보류 시작: " : "이미 보류 중: ") + describe(hold));
        return 0;
      }
      int released =
          jdbc.update(
              "UPDATE state.sms_send_hold SET released_at = ? WHERE id = ? AND released_at IS NULL",
              Timestamp.from(Instant.now()),
              releaseId);
      if (released == 1) {
        out.println("보류 해제: " + releaseId);
        return 0;
      }
      out.println(
          "그 ID는 지금 걸린 보류가 아니라 바꾸지 않았어요. 지금: "
              + active(jdbc).map(SmsHoldCommand::describe).orElse("보류 없음"));
      return 3;
    } catch (RuntimeException e) {
      err.println("문자 보류를 다루지 못했어요(보류는 그대로): " + e.getClass().getSimpleName());
      return 1;
    }
  }

  private static Optional<Map<String, Object>> active(JdbcTemplate jdbc) {
    return jdbc
        .queryForList(
            "SELECT id, reason, started_at FROM state.sms_send_hold WHERE released_at IS NULL")
        .stream()
        .findFirst();
  }

  private static String describe(Map<String, Object> hold) {
    return hold.get("id") + " " + hold.get("reason") + " " + hold.get("started_at");
  }

  /** DB 연결과 JdbcTemplate만. */
  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration({DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class})
  static class Db {}
}
