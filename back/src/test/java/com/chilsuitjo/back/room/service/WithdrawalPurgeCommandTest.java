package com.chilsuitjo.back.room.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.junit.jupiter.api.Test;

/** 삭제 작업 명령의 인자·종료 코드(#775 D 운영 계약 1·2). DB가 필요한 실행은 {@code WithdrawalPurgeJobSchemaTest}가 본다. */
class WithdrawalPurgeCommandTest {

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  @Test
  void onlyTheExactSingleArgumentIsAccepted() {
    assertThat(run()).isEqualTo(2);
    assertThat(run("--purge-withdrawals", "--spring.datasource.url=jdbc:x")).isEqualTo(2);
    assertThat(run("--purge-withdrawals=now")).isEqualTo(2);
    assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
  }

  @Test
  void anyArgumentStartingWithTheCommandIsThisCommand() {
    assertThat(WithdrawalPurgeCommand.isRequested(new String[] {"--purge-withdrawals-all"}))
        .isTrue();
    assertThat(WithdrawalPurgeCommand.isRequested(new String[] {})).isFalse();
    assertThat(WithdrawalPurgeCommand.isRequested(new String[] {"--verify-chain-all"})).isFalse();
  }

  @Test
  void unreachableDatabaseIsExitThree() {
    int code =
        WithdrawalPurgeCommand.compute(
            new String[] {
              "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
              "--spring.datasource.username=x",
              "--spring.datasource.password=x",
              "--spring.datasource.hikari.connection-timeout=250"
            },
            Clock.systemUTC(),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    assertThat(code).isEqualTo(3);
    assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
  }

  private int run(String... args) {
    return WithdrawalPurgeCommand.run(
        args,
        new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
  }
}
