package com.chilsuitjo.back.room.service;

import java.io.PrintStream;
import java.time.Clock;
import java.util.Arrays;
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
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 탈퇴 삭제 작업 일회성 명령 {@value #COMMAND}(#775 Q2·2번, D 운영 계약 2026-12-01). 앱과 같은 이미지로 Purge 역할 접속에서 돌리고
 * 웹·작업자· 스케줄러·Migration·JPA를 띄우지 않는다({@code ActionChainVerifyCommand}와 같은 방식). 하루 두 번 부르는 타이머·Purge
 * 비밀 파일은 운영 연결(#775 7번, D) 몫이고, 그 전에는 아무도 부르지 않는다. 접속은 Spring 기본 {@code spring.datasource.*}로 받는다.
 *
 * <ul>
 *   <li>인자는 {@value #COMMAND} 하나만. 다른 인자와 함께 주면 아무것도 하지 않고 종료 2(DB 설정을 인자로 바꿔 다른 DB를 지우지 않게). 인자 없이
 *       뜬 앱은 이 명령을 부르지 않는다
 *   <li>일: {@link WithdrawalPurgeJob}. 기한 넘긴 대상도 지운다
 *   <li>마지막에 한 줄(수만): {@code purge-withdrawals processed=<n> kept=<n> failed=<n> remaining=<n>
 *       due_soon=<n> overdue=<n>}. {@code kept}는 {@code processed} 가운데 지우지 않고 남긴 수({@code KEPT_*}),
 *       {@code remaining}은 끝난 뒤 남은 대상(실패 포함), {@code due_soon}은 남은 것 가운데 마지막 날 전날·마지막 날인 수, {@code
 *       overdue}는 이번에 기한 넘겨 처리한 수 + 남은 것 가운데 넘긴 수
 * </ul>
 *
 * <p>종료 코드: 0 모두 처리·기한 초과 없음, 4 일부 실패(남은 대상 있음), 5 기한 초과 대상 있음(처리했어도 알림용, 4보다 먼저), 3 DB 연결 실패(타이머가
 * 다시 시도), 2 인자 오류, 1 그 밖의 DB 오류(권한 포함, 다시 시도해도 같음).
 */
public final class WithdrawalPurgeCommand {

  public static final String COMMAND = "--purge-withdrawals";

  /** 한 번에 읽는 대상 수. */
  static final int PAGE = 100;

  private WithdrawalPurgeCommand() {}

  /** 이 접두어로 시작하는 인자가 하나라도 있으면 늘 이 명령이다. 잘못 친 이름이 앱 기동으로 넘어가지 않게 한다. */
  public static boolean isRequested(String[] args) {
    return Arrays.stream(args).anyMatch(a -> a.startsWith(COMMAND));
  }

  public static int execute(String[] args) {
    return run(args, System.out, System.err);
  }

  /** 운영 입구. 인자는 명령 하나만 받는다. */
  static int run(String[] args, PrintStream out, PrintStream err) {
    if (args.length != 1 || !args[0].equals(COMMAND)) {
      err.println("인자는 " + COMMAND + " 하나만 받아요(다른 인자 없이)");
      return 2;
    }
    return compute(new String[0], Clock.systemUTC(), out, err);
  }

  /** 시험만 DB 연결 인자와 시계를 준다. 운영 입구({@link #run})는 늘 빈 배열과 시스템 시계다. */
  static int compute(String[] extraArgs, Clock clock, PrintStream out, PrintStream err) {
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(Db.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties("logging.level.root=OFF")
            .run(extraArgs)) {
      DataSource dataSource = context.getBean(DataSource.class);
      TransactionTemplate tx =
          new TransactionTemplate(new DataSourceTransactionManager(dataSource));
      WithdrawalPurgeJob.Summary s;
      try {
        s = new WithdrawalPurgeJob(new JdbcTemplate(dataSource), tx, clock, PAGE).run();
      } catch (RuntimeException e) {
        if (WithdrawalPurgeJob.connectionFailure(e)) {
          err.println("DB에 연결하지 못했어요: " + e.getClass().getSimpleName());
          return 3;
        }
        err.println("삭제 작업을 마치지 못했어요: " + e.getClass().getSimpleName());
        return 1;
      }
      out.println(
          "purge-withdrawals processed="
              + s.processed()
              + " kept="
              + s.kept()
              + " failed="
              + s.failed()
              + " remaining="
              + s.remaining()
              + " due_soon="
              + s.dueSoon()
              + " overdue="
              + s.overdue());
      if (s.overdue() > 0) {
        return 5;
      }
      return s.failed() > 0 ? 4 : 0;
    } catch (RuntimeException e) {
      err.println("삭제 작업을 시작하지 못했어요: " + e.getClass().getSimpleName());
      return 1;
    }
  }

  /** DB 연결과 JdbcTemplate만. */
  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration({DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class})
  static class Db {}
}
