package com.chilsuitjo.back.global.config;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 앱 연결 풀의 PostgreSQL 잠금 대기·문장 실행 제한(#570). 오래 걸리는 트랜잭션이 호실 잠금을 붙잡아도 같은 호실의 다른 요청이 끝없이 기다리지 않게, 연결마다
 * {@code lock_timeout}·{@code statement_timeout}을 건다. 걸리면 {@code GlobalExceptionHandler}가 {@code
 * 503 TRY_AGAIN}으로 바꾼다.
 *
 * <p><b>왜 코드로, 왜 연결 초기 SQL로 거나</b>: prod의 {@code SsmProdSettingsGuard}는 SSM 세
 * 값(url·username·password) 밖의 {@code spring.datasource.*}를 어느 출처에서도 받지 않아, {@code
 * spring.datasource.hikari.*}로 두면 운영이 시작하지 않는다. 또 prod 기동 테스트({@code ProdStartupIntegrationTest})는
 * 앱 풀의 PgJDBC 연결 속성({@code data-source-properties})이 비어 있어야 한다고 고정한다(연결 설정으로 URL 검사를 우회하지 못하게). 그래서
 * 값은 {@code app.db.*}에서 읽고, 앱이 만든 {@link HikariDataSource}에 풀이 시작하기 전 Hikari 연결 초기 SQL({@code
 * connectionInitSql}, 새 연결마다 한 번)로 붙인다. 연결 속성·JDBC URL·DB 역할({@code ALTER ROLE})에는 걸지 않는다(#570 D
 * 의견: URL을 같이 쓰는 곳·사람이 읽는 계정에까지 걸리지 않게).
 *
 * <p><b>마이그레이션에는 걸리지 않는다</b>: 운영 마이그레이션({@code MigrationMode})은 Spring 컨텍스트 없이 Hikari를 따로 만든다. 인덱스
 * 만들기 같은 문장은 오래 걸릴 수 있어 {@code statement_timeout}을 걸면 안 된다. local·test에서 앱이 시작하며 돌리는 Flyway는 앱 연결
 * 풀을 써서 이 제한을 받지만, 빈 DB라 금방 끝난다.
 */
@Configuration
public class DbTimeouts {

  static final String LOCK_TIMEOUT = "app.db.lock-timeout";
  static final String STATEMENT_TIMEOUT = "app.db.statement-timeout";

  /**
   * 앱 {@link HikariDataSource}에 제한을 붙인다. {@code BeanPostProcessor}라 다른 빈보다 먼저 만들어지도록 정적 메서드로 둔다.
   *
   * @throws IllegalStateException 값이 없거나 0 이하이거나, 잠금 대기가 문장 실행보다 길 때(기동 실패)
   */
  @Bean
  static BeanPostProcessor dbTimeoutsPostProcessor(Environment environment) {
    Binder binder = Binder.get(environment);
    String initSql =
        initSql(
            binder.bind(LOCK_TIMEOUT, Duration.class).orElse(null),
            binder.bind(STATEMENT_TIMEOUT, Duration.class).orElse(null));
    return new BeanPostProcessor() {
      @Override
      public Object postProcessBeforeInitialization(Object bean, String beanName) {
        if (bean instanceof HikariDataSource dataSource) {
          apply(dataSource, initSql);
        }
        return bean;
      }
    };
  }

  /**
   * 새 연결마다 한 번 도는 SQL. 문장 하나로 두 설정을 세션 값으로 건다({@code set_config(…, false)}). 밀리초로 넘겨 단위 해석이 서버마다
   * 달라지지 않게 한다.
   */
  static String initSql(Duration lockTimeout, Duration statementTimeout) {
    requirePositive(LOCK_TIMEOUT, lockTimeout);
    requirePositive(STATEMENT_TIMEOUT, statementTimeout);
    if (lockTimeout.compareTo(statementTimeout) > 0) {
      throw new IllegalStateException(LOCK_TIMEOUT + "는 " + STATEMENT_TIMEOUT + "보다 길 수 없다");
    }
    return "SELECT set_config('lock_timeout', '"
        + lockTimeout.toMillis()
        + "', false), set_config('statement_timeout', '"
        + statementTimeout.toMillis()
        + "', false)";
  }

  /**
   * 풀이 시작하기 전에만 부른다. 다른 연결 초기 SQL이 이미 있으면 덮지 않고 그 뒤에 잇는다(그것을 먼저 실행). 테스트 여럿이 {@code
   * spring.datasource.hikari.connection-init-sql}로 {@code search_path}를 정하고, PgJDBC는 {@code ;}로 이은
   * 여러 문장을 차례로 실행한다. prod는 가드가 그 설정을 막아 늘 이 SQL 하나다.
   */
  static void apply(HikariDataSource dataSource, String initSql) {
    String existing = dataSource.getConnectionInitSql();
    if (existing == null || existing.isBlank()) {
      dataSource.setConnectionInitSql(initSql);
      return;
    }
    String trimmed = existing.strip();
    dataSource.setConnectionInitSql(
        (trimmed.endsWith(";") ? trimmed.substring(0, trimmed.length() - 1) : trimmed)
            + "; "
            + initSql);
  }

  private static void requirePositive(String key, Duration value) {
    if (value == null) {
      throw new IllegalStateException(key + "가 없다");
    }
    if (value.isNegative() || value.isZero() || value.toMillis() == 0) {
      throw new IllegalStateException(key + "는 1밀리초 이상이어야 한다");
    }
  }
}
