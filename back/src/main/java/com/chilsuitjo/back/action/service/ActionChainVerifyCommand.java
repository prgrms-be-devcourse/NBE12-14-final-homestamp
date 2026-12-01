package com.chilsuitjo.back.action.service;

import java.io.PrintStream;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 행동 해시 체인을 다시 계산해 위변조를 찾는 일회성 읽기 명령(#749, 04 4-0 해시 체인). 앱과 같은 이미지로 돌리고 웹·작업자·스케줄러·Migration·JPA를
 * 띄우지 않는다(DB 연결 하나만, {@code SmsHoldCommand}와 같은 방식). 화면·API는 두지 않는다 (decisions 2026-11-18).
 *
 * <ul>
 *   <li>{@value #ONE}{@code =<호실 기록 ID>}: 그 호실 하나
 *   <li>{@value #ALL}: 머리나 행동이 있는 모든 호실. 호실 ID 순으로 쪽 단위로 읽고, 호실마다 트랜잭션을 나눈다
 *   <li>출력(호실마다 한 줄): {@code room=<ID> result=ok|broken|unverifiable checked=<n>
 *       content_checked=<n> content_skipped=<n> first_broken_seq=<n>|- kind=<종류>|-}. {@code
 *       content_checked}는 판에서 지문을 다시 계산해 맞은 행동 수, {@code content_skipped}는 지문이 있지만 포트가 없어 확인하지 않은
 *       행동 수(지금은 수리 내용만 확인). 이름·번호·사유·payload·해시·판 내용은 쓰지 않는다(운영 로그에 개인정보를 남기지 않음)
 *   <li>하지 않는 것: DB 쓰기(호실마다 {@code REPEATABLE READ} 읽기 전용 트랜잭션의 SELECT만), 고치기, 알림
 *   <li>{@code log.deletion_log}를 읽어야 해서 앱 역할로는 권한 오류(종료 1)다. 사람 읽기 역할로 돌린다(런북 「DB-보관-삭제」)
 * </ul>
 *
 * <p>{@code --verify-chain}으로 시작하는 인자가 하나라도 있으면 앱을 띄우지 않고 이 명령으로 본다. 인자는 명령 하나만 받는다(DB 설정을 인자로 바꿔
 * 다른 DB를 보고도 0으로 끝나지 않게).
 *
 * <p>종료 코드: 0 모두 맞음, 3 깨졌거나 확인하지 못한 호실이 있음, 2 인자 오류, 1 DB 오류(권한 포함. 그때까지 본 호실의 줄은 나온다).
 */
public final class ActionChainVerifyCommand {

  public static final String ONE = "--verify-chain";
  public static final String ALL = "--verify-chain-all";

  /** 이 접두어로 시작하는 인자가 하나라도 있으면 늘 이 명령이다. 잘못 친 이름이 앱 기동으로 넘어가지 않게 한다. */
  static final String PREFIX = "--verify-chain";

  /** {@value #ALL}가 한 번에 읽는 호실 수. */
  static final int ROOM_PAGE = 200;

  private ActionChainVerifyCommand() {}

  public static boolean isRequested(String[] args) {
    return Arrays.stream(args).anyMatch(a -> a.startsWith(PREFIX));
  }

  /**
   * @param sources 내용 지문 포트를 만드는 함수. {@code action}은 도메인을 모르므로 {@code BackApplication}이 넘긴다(지금은 수리
   *     내용)
   */
  public static int execute(
      String[] args, List<Function<JdbcTemplate, ContentDigestSource>> sources) {
    return run(args, sources, System.out, System.err);
  }

  /** 운영 입구. 인자는 명령 하나만 받는다. */
  static int run(
      String[] args,
      List<Function<JdbcTemplate, ContentDigestSource>> sources,
      PrintStream out,
      PrintStream err) {
    if (args.length != 1) {
      err.println("인자는 명령 하나만 받아요: " + ONE + "=<호실 기록 ID> 또는 " + ALL + " (다른 인자 없이)");
      return 2;
    }
    return compute(args, new String[0], sources, ActionChainVerifier.DEFAULT_PAGE_SIZE, out, err);
  }

  /** 시험만 DB 연결 인자와 작은 쪽 크기를 준다. 운영 입구({@link #run})는 늘 빈 배열과 기본 쪽 크기다. */
  static int compute(
      String[] args,
      String[] extraArgs,
      List<Function<JdbcTemplate, ContentDigestSource>> sources,
      int pageSize,
      PrintStream out,
      PrintStream err) {
    List<String> commands = Arrays.stream(args).filter(a -> a.startsWith(PREFIX)).toList();
    if (commands.size() != 1
        || !(commands.getFirst().equals(ALL) || commands.getFirst().startsWith(ONE + "="))) {
      err.println("명령은 하나만: " + ONE + "=<호실 기록 ID> 또는 " + ALL);
      return 2;
    }
    UUID room = null;
    if (!commands.getFirst().equals(ALL)) {
      try {
        room = UUID.fromString(commands.getFirst().substring((ONE + "=").length()));
      } catch (RuntimeException e) {
        err.println(ONE + "=<호실 기록 ID>의 ID가 올바르지 않아요");
        return 2;
      }
    }
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(Db.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties("logging.level.root=OFF")
            .run(extraArgs)) {
      DataSource dataSource = context.getBean(DataSource.class);
      JdbcTemplate jdbc = new JdbcTemplate(dataSource);
      ActionChainVerifier verifier =
          new ActionChainVerifier(
              jdbc, sources.stream().map(source -> source.apply(jdbc)).toList(), pageSize);
      TransactionTemplate tx =
          new TransactionTemplate(new DataSourceTransactionManager(dataSource));
      tx.setReadOnly(true);
      // 한 호실은 한 스냅숏으로 본다. 읽는 사이 새 행동이 붙어도 머리와 어긋나 보이지 않게
      tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
      try {
        if (room != null) {
          UUID one = room;
          return report(tx.execute(status -> verifier.verify(one)), out) ? 0 : 3;
        }
        boolean allOk = true;
        UUID after = ActionChainVerifier.FIRST;
        while (true) {
          UUID from = after;
          List<UUID> rooms = tx.execute(status -> verifier.roomsAfter(from, ROOM_PAGE));
          for (UUID each : rooms) {
            allOk &= report(tx.execute(status -> verifier.verify(each)), out);
          }
          if (rooms.size() < ROOM_PAGE) {
            return allOk ? 0 : 3;
          }
          after = rooms.getLast();
        }
      } catch (RuntimeException e) {
        err.println(failure(e));
        return 1;
      }
    } catch (RuntimeException e) {
      err.println("검증을 시작하지 못했어요: " + e.getClass().getSimpleName());
      return 1;
    }
  }

  /** 한 줄을 쓰고 맞으면 true. */
  private static boolean report(ActionChainVerifier.Result r, PrintStream out) {
    String result =
        r.ok()
            ? "ok"
            : r.kind() == ActionChainVerifier.Kind.UNSUPPORTED_VERSION ? "unverifiable" : "broken";
    out.println(
        "room="
            + r.roomRecordId()
            + " result="
            + result
            + " checked="
            + r.checked()
            + " content_checked="
            + r.contentChecked()
            + " content_skipped="
            + r.contentSkipped()
            + " first_broken_seq="
            + (r.firstBrokenSeq() == null ? "-" : r.firstBrokenSeq())
            + " kind="
            + (r.kind() == null ? "-" : r.kind().name()));
    return r.ok();
  }

  /** DB 오류 한 줄. 메시지에 값이 섞일 수 있어 쓰지 않고, 권한 오류만 따로 알린다. */
  private static String failure(RuntimeException e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof SQLException sql && "42501".equals(sql.getSQLState())) {
        return "읽을 권한이 없어요: 행동·삭제 기록·체인 머리를 읽는 계정(사람 읽기 역할)으로 돌려요. 앱 역할은 삭제 기록을 읽지 못해요";
      }
    }
    return "체인을 읽지 못했어요: " + e.getClass().getSimpleName();
  }

  /** DB 연결과 JdbcTemplate만. */
  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration({DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class})
  static class Db {}
}
