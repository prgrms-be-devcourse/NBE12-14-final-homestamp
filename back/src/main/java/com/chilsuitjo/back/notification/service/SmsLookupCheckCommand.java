package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.repository.SolapiClient;
import com.chilsuitjo.back.notification.repository.SolapiSettings;
import com.chilsuitjo.back.notification.repository.SolapiSmsGateway;
import java.io.PrintStream;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 묶음 ID로 문자를 찾는 길(OPS-1 ④, #686 {@code SolapiClient.findByBatch})이 실제 업체에서 맞게 찾는지 운영자가 한 통으로 확인하는
 * 일회성 읽기 명령(인프라 제안 + B 수정 합의, 2026-12-01). 앱과 같은 이미지·같은 설정(prod는 SSM)으로 돌리고,
 * 웹·작업자·스케줄러·Migration·JPA를 띄우지 않는다(DB 연결 하나만, {@link SmsHoldCommand}와 같은 방식).
 *
 * <p>{@value #CHECK}{@code =<통지 ID>}: 그 문자 통지를 이끈 통지(묶음 ID)로 조회기와 <b>같은 범위·쪽 수·예산</b>({@link
 * SolapiSmsGateway#lookupWindow}, {@link SolapiSmsGateway#newLookupBudget}, {@link
 * SolapiSmsGateway#LOOKUP_PAGES_PER_MESSAGE})으로 업체 목록을 한 번 묻고 한 줄로 알린다. 입력 통지가 묶음의 한 통이면 이끈 통지로 바꿔
 * 본다.
 *
 * <ul>
 *   <li>하지 않는 것: 문자 보내기, DB 쓰기(읽기 전용 트랜잭션의 SELECT만), 다시 시도. 업체에는 목록 조회({@code GET} 목록)만 부른다
 *   <li>출력(한 줄): {@code lead=self|other found=<찾은 메시지 수> statuses=<결과 코드:수,...>
 *       stored_id=present|absent match=yes|no|n/a incomplete=true|false}. 번호·본문·키·메시지 ID·저장된 메시지 ID
 *       값은 쓰지 않는다({@code stored_id}는 저장 여부만)
 *   <li>대상: 문자 채널, 보낸 시각이 있고, 상태가 보냄·전달됨·실패. 묶음 ID가 없으면(보내지 않았거나 그 칸 전의 줄) 대상이 아니다
 *   <li>{@code app.sms.mode=solapi}이고 솔라피 설정이 모두 있을 때만 업체에 붙는다. 아니면(local·test 기본 등) 진짜 확인으로 잘못 읽히지
 *       않게 종료 2다
 * </ul>
 *
 * <p>종료 코드: 0 정확히 한 통을 찾았고 저장된 메시지 ID와 같음(또는 저장된 ID 없음), 3 조회기가 쓰지 않을 결과(찾은 한 통이 저장된 ID와 다름, 또는 여러
 * 통), 4 다 보았지만 못 찾음, 5 다 보지 못함·호출 한도·업체 오류, 2 인자 오류·대상 아님·solapi 아님, 1 DB 오류. 실제 업체 실행은 매번 사용자 승인
 * 뒤에 한다.
 */
public final class SmsLookupCheckCommand {

  public static final String CHECK = "--sms-lookup-check";

  /** 이 접두어로 시작하는 인자가 하나라도 있으면 늘 이 명령이다. 잘못 친 이름이 앱 기동으로 넘어가지 않게 한다. */
  static final String PREFIX = "--sms-lookup";

  private static final Set<String> ELIGIBLE = Set.of("SENT", "DELIVERED", "FAILED");

  private SmsLookupCheckCommand() {}

  public static boolean isRequested(String[] args) {
    return Arrays.stream(args).anyMatch(a -> a.startsWith(PREFIX));
  }

  public static int execute(String[] args) {
    return run(args, System.out, System.err);
  }

  /** 운영 입구. 인자는 명령 하나만 받는다(DB·업체 설정을 인자로 바꿔 다른 곳을 보고도 0으로 끝나지 않게, {@link SmsHoldCommand}와 같음). */
  static int run(String[] args, PrintStream out, PrintStream err) {
    if (args.length != 1) {
      err.println("인자는 명령 하나만 받아요: " + CHECK + "=<통지 ID> (다른 인자 없이)");
      return 2;
    }
    return compute(args, new String[0], out, err);
  }

  /** 시험만 DB·가짜 업체 인자를 더한다({@code extraArgs}). 운영 입구({@link #run})는 늘 빈 배열이다. */
  static int compute(String[] args, String[] extraArgs, PrintStream out, PrintStream err) {
    List<String> commands = Arrays.stream(args).filter(a -> a.startsWith(PREFIX)).toList();
    if (commands.size() != 1 || !commands.getFirst().startsWith(CHECK + "=")) {
      err.println("명령은 하나만: " + CHECK + "=<통지 ID>");
      return 2;
    }
    UUID noticeId;
    try {
      noticeId = UUID.fromString(commands.getFirst().substring((CHECK + "=").length()));
    } catch (RuntimeException e) {
      err.println(CHECK + "=<통지 ID>의 ID가 올바르지 않아요");
      return 2;
    }
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(Db.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties("logging.level.root=OFF")
            .run(extraArgs)) {
      Environment env = context.getEnvironment();
      Optional<SolapiSettings> settings = settings(env);
      if (settings.isEmpty()) {
        err.println("app.sms.mode=solapi와 솔라피 설정이 있어야 해요(진짜 확인이 아니므로 묻지 않음)");
        return 2;
      }
      Optional<Target> target;
      try {
        target = read(context.getBean(DataSource.class), noticeId, err);
      } catch (RuntimeException e) {
        err.println("통지를 읽지 못했어요: " + e.getClass().getSimpleName());
        return 1;
      }
      if (target.isEmpty()) {
        return 2;
      }
      Duration lookback =
          env.getProperty(
              SolapiSmsGateway.LOOKBACK, Duration.class, SolapiSmsGateway.DEFAULT_LOOKBACK);
      return ask(target.get(), settings.get(), lookback, out, err);
    } catch (RuntimeException e) {
      err.println("확인을 시작하지 못했어요: " + e.getClass().getSimpleName());
      return 1;
    }
  }

  /** 묻을 문자: 이끈 통지(묶음 ID)와 그 보낸 시각·저장된 메시지 ID. */
  private record Target(UUID leadId, boolean self, Instant sentAt, String storedId) {}

  private static Optional<SolapiSettings> settings(Environment env) {
    if (!"solapi".equals(env.getProperty("app.sms.mode"))) {
      return Optional.empty();
    }
    String baseUrl = env.getProperty("app.sms.solapi.base-url");
    String apiKey = env.getProperty("app.sms.solapi.api-key");
    String apiSecret = env.getProperty("app.sms.solapi.api-secret");
    String sender = env.getProperty("app.sms.solapi.sender");
    if (blank(baseUrl) || blank(apiKey) || blank(apiSecret) || blank(sender)) {
      return Optional.empty();
    }
    return Optional.of(
        new SolapiSettings(
            URI.create(baseUrl),
            apiKey,
            apiSecret,
            sender,
            env.getProperty(
                "app.sms.solapi.connect-timeout", Duration.class, Duration.ofSeconds(2)),
            env.getProperty(
                "app.sms.solapi.response-timeout", Duration.class, Duration.ofSeconds(3))));
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  /** 읽기 전용 트랜잭션에서 SELECT만 한다. 대상이 아니면 이유를 알리고 빈 값. */
  private static Optional<Target> read(DataSource dataSource, UUID noticeId, PrintStream err) {
    TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    tx.setReadOnly(true);
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    return tx.execute(status -> {
      Optional<Map<String, Object>> notice = row(jdbc, noticeId);
      if (notice.isEmpty()) {
        err.println("그 통지가 없어요");
        return Optional.empty();
      }
      Optional<String> reason = notEligible(notice.get());
      if (reason.isPresent()) {
        err.println("대상이 아니에요: " + reason.get());
        return Optional.empty();
      }
      UUID leadId = (UUID) notice.get().get("batch_lead_id");
      boolean self = leadId.equals(noticeId);
      Map<String, Object> lead = self ? notice.get() : row(jdbc, leadId).orElse(null);
      if (lead == null || lead.get("sent_at") == null) {
        err.println("대상이 아니에요: 이끈 통지의 보낸 시각이 없음");
        return Optional.empty();
      }
      return Optional.of(
          new Target(
              leadId,
              self,
              ((Timestamp) lead.get("sent_at")).toInstant(),
              (String) lead.get("provider_message_id")));
    });
  }

  private static Optional<Map<String, Object>> row(JdbcTemplate jdbc, UUID id) {
    return jdbc
        .queryForList(
            "SELECT channel, status, sent_at, provider_message_id, batch_lead_id"
                + " FROM state.notice WHERE id = ?",
            id)
        .stream()
        .findFirst();
  }

  private static Optional<String> notEligible(Map<String, Object> notice) {
    if (!"SMS".equals(notice.get("channel"))) {
      return Optional.of("문자 통지가 아님");
    }
    if (!ELIGIBLE.contains((String) notice.get("status"))) {
      return Optional.of("보냄·전달됨·실패가 아님(" + notice.get("status") + ")");
    }
    if (notice.get("sent_at") == null) {
      return Optional.of("보낸 시각이 없음");
    }
    if (notice.get("batch_lead_id") == null) {
      return Optional.of("묶음 ID가 없음");
    }
    return Optional.empty();
  }

  /** 업체 목록을 한 번 묻는다. 문자를 보내지 않는다(범위는 모든 번호 거절). 다시 시도하지 않는다. */
  private static int ask(
      Target target, SolapiSettings settings, Duration lookback, PrintStream out, PrintStream err) {
    SolapiClient client = new SolapiClient(settings, Clock.systemUTC(), phone -> false);
    SolapiSmsGateway.LookupWindow window = SolapiSmsGateway.lookupWindow(target.sentAt(), lookback);
    String lead = "lead=" + (target.self() ? "self" : "other");
    String stored = " stored_id=" + (blank(target.storedId()) ? "absent" : "present");
    List<SolapiClient.ListedMessage> matches;
    try {
      matches =
          client.findByBatch(
              target.leadId().toString(),
              window.from(),
              window.to(),
              SolapiSmsGateway.newLookupBudget(),
              SolapiSmsGateway.LOOKUP_PAGES_PER_MESSAGE);
    } catch (SolapiClient.Incomplete e) {
      out.println(lead + " found=? statuses=?" + stored + " match=n/a incomplete=true");
      return 5;
    } catch (SolapiClient.RateLimited e) {
      out.println(lead + " found=? statuses=?" + stored + " match=n/a incomplete=true");
      err.println("호출 한도에 걸렸어요(다시 시도하지 않음)");
      return 5;
    } catch (RuntimeException e) {
      // 업체 오류(IllegalStateException)와 그 밖 호출 중 예외는 모두 5다(1은 DB 오류만). 메시지는 쓰지 않는다
      out.println(lead + " found=? statuses=?" + stored + " match=n/a incomplete=true");
      err.println("업체 목록을 묻지 못했어요: " + e.getClass().getSimpleName());
      return 5;
    }
    List<String> ids =
        matches.stream()
            .map(SolapiClient.ListedMessage::messageId)
            .filter(id -> !blank(id))
            .distinct()
            .toList();
    String statuses =
        matches.stream()
            .collect(
                Collectors.groupingBy(
                    m -> blank(m.statusCode()) ? "none" : m.statusCode(),
                    TreeMap::new,
                    Collectors.counting()))
            .entrySet()
            .stream()
            .map(e -> e.getKey() + ":" + e.getValue())
            .collect(Collectors.joining(","));
    String match;
    int exit;
    if (ids.isEmpty()) {
      match = "n/a";
      exit = 4;
    } else if (ids.size() > 1) {
      // 조회기는 정확히 한 통일 때만 그 ID를 쓴다(여럿이면 버림). 진단이 0이면 켜도 된다고 잘못 읽히므로 3이다
      match = blank(target.storedId()) ? "n/a" : (ids.contains(target.storedId()) ? "yes" : "no");
      exit = 3;
    } else if (blank(target.storedId())) {
      match = "n/a";
      exit = 0;
    } else if (ids.contains(target.storedId())) {
      match = "yes";
      exit = 0;
    } else {
      match = "no";
      exit = 3;
    }
    out.println(
        lead
            + " found="
            + ids.size()
            + " statuses="
            + statuses
            + stored
            + " match="
            + match
            + " incomplete=false");
    return exit;
  }

  /** DB 연결과 JdbcTemplate만. */
  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration({DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class})
  static class Db {}
}
