package com.chilsuitjo.back.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 앱 연결 풀의 잠금 대기·문장 실행 제한 SQL과 값 검사(#570). 실제 연결에 걸리는지는 {@code DbTimeoutApiTest}가 본다. */
class DbTimeoutsTest {

  @Test
  void 연결_초기_SQL은_문장_하나로_두_제한을_밀리초로_건다() {
    assertThat(DbTimeouts.initSql(Duration.ofSeconds(3), Duration.ofSeconds(15)))
        .isEqualTo(
            "SELECT set_config('lock_timeout', '3000', false),"
                + " set_config('statement_timeout', '15000', false)");
  }

  @Test
  void 값이_없거나_0_이하이거나_잠금_대기가_더_길면_기동하지_않는다() {
    assertThatThrownBy(() -> DbTimeouts.initSql(null, Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(DbTimeouts.LOCK_TIMEOUT);
    assertThatThrownBy(() -> DbTimeouts.initSql(Duration.ofSeconds(3), Duration.ZERO))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(DbTimeouts.STATEMENT_TIMEOUT);
    assertThatThrownBy(() -> DbTimeouts.initSql(Duration.ofSeconds(-1), Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class);
    // 1밀리초보다 짧으면 0으로 잘려 제한이 꺼지므로 받지 않는다(PostgreSQL에서 0은 "제한 없음")
    assertThatThrownBy(() -> DbTimeouts.initSql(Duration.ofNanos(1), Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> DbTimeouts.initSql(Duration.ofSeconds(20), Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 연결_속성은_건드리지_않고_다른_초기_SQL이_있으면_그_뒤에_잇는다() {
    try (HikariDataSource empty = new HikariDataSource();
        HikariDataSource existing = new HikariDataSource();
        HikariDataSource withSemicolon = new HikariDataSource()) {
      DbTimeouts.apply(empty, "SELECT 1");
      existing.setConnectionInitSql("SET search_path TO state, public");
      DbTimeouts.apply(existing, "SELECT 1");
      withSemicolon.setConnectionInitSql("SET search_path TO state;  ");
      DbTimeouts.apply(withSemicolon, "SELECT 1");

      assertThat(empty.getConnectionInitSql()).isEqualTo("SELECT 1");
      // prod 기동 테스트가 고정하는 "연결 속성 없음"을 지킨다
      assertThat(empty.getDataSourceProperties()).isEmpty();
      assertThat(existing.getConnectionInitSql())
          .isEqualTo("SET search_path TO state, public; SELECT 1");
      assertThat(withSemicolon.getConnectionInitSql())
          .isEqualTo("SET search_path TO state; SELECT 1");
    }
  }
}
