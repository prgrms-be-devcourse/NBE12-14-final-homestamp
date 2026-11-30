package com.chilsuitjo.back.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 앱 연결 풀의 잠금 대기·문장 실행 제한 글자와 값 검사(#570). 실제 연결에 걸리는지는 {@code DbTimeoutApiTest}가 본다. */
class DbTimeoutsTest {

  @Test
  void 시작_옵션은_밀리초로_두_제한을_건다() {
    assertThat(DbTimeouts.options(Duration.ofSeconds(3), Duration.ofSeconds(15)))
        .isEqualTo("-c lock_timeout=3000 -c statement_timeout=15000");
  }

  @Test
  void 값이_없거나_0_이하이거나_잠금_대기가_더_길면_기동하지_않는다() {
    assertThatThrownBy(() -> DbTimeouts.options(null, Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(DbTimeouts.LOCK_TIMEOUT);
    assertThatThrownBy(() -> DbTimeouts.options(Duration.ofSeconds(3), Duration.ZERO))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(DbTimeouts.STATEMENT_TIMEOUT);
    assertThatThrownBy(() -> DbTimeouts.options(Duration.ofSeconds(-1), Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class);
    // 1밀리초보다 짧으면 0으로 잘려 제한이 꺼지므로 받지 않는다(PostgreSQL에서 0은 "제한 없음")
    assertThatThrownBy(() -> DbTimeouts.options(Duration.ofNanos(1), Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> DbTimeouts.options(Duration.ofSeconds(20), Duration.ofSeconds(15)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 이미_있는_시작_옵션은_지우지_않고_뒤에_붙인다() {
    try (HikariDataSource empty = new HikariDataSource();
        HikariDataSource existing = new HikariDataSource()) {
      DbTimeouts.apply(empty, "-c lock_timeout=3000");
      existing.addDataSourceProperty(DbTimeouts.OPTIONS, "-c search_path=public");
      DbTimeouts.apply(existing, "-c lock_timeout=3000");

      assertThat(empty.getDataSourceProperties().get(DbTimeouts.OPTIONS))
          .isEqualTo("-c lock_timeout=3000");
      assertThat(existing.getDataSourceProperties().get(DbTimeouts.OPTIONS))
          .isEqualTo("-c search_path=public -c lock_timeout=3000");
    }
  }
}
