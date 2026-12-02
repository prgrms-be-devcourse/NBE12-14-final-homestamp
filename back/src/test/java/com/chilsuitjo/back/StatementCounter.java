package com.chilsuitjo.back;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

/**
 * 한 동작 동안 Hibernate가 준비한 SQL 문장 수. 기록이 늘어도 조회 수가 그대로인지(N+1이 없는지) 보는 테스트가 쓴다(#836). 통계는 세는 동안만 켜서
 * 테스트 문맥을 따로 띄우지 않는다. Hibernate를 거친 문장만 센다(JdbcTemplate으로 보낸 문장은 빠진다).
 */
public final class StatementCounter {

  /** 세는 동작. */
  @FunctionalInterface
  public interface Action {
    void run() throws Exception;
  }

  private StatementCounter() {}

  /** 동작을 한 번 미리 해 두고(처음 한 번만 읽는 값을 빼려고), 다시 할 때의 문장 수를 센다. */
  public static long count(EntityManagerFactory emf, Action action) throws Exception {
    Statistics statistics = emf.unwrap(SessionFactory.class).getStatistics();
    action.run();
    statistics.setStatisticsEnabled(true);
    try {
      statistics.clear();
      action.run();
      return statistics.getPrepareStatementCount();
    } finally {
      statistics.setStatisticsEnabled(false);
    }
  }
}
