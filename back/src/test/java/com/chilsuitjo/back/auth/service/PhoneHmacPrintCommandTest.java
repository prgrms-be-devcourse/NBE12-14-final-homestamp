package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.service.PhoneHmacs;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 허용 목록 값 일회성 명령(#588·#635). 시험용 키만 쓴다(운영 키·실제 번호 없음). */
class PhoneHmacPrintCommandTest {

  private static final String CODE = "--app.keys.verify-code=test-code-key";
  private static final String TICKET = "--app.keys.verify-ticket=test-ticket-key";
  private static final String PHONE = "--app.keys.phone-hmac=test-phone-key";

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  private int run(List<String> lines, String... extra) {
    String[] args = new String[3 + extra.length + 1];
    args[0] = PhoneHmacPrintCommand.ARGUMENT;
    args[1] = CODE;
    args[2] = TICKET;
    args[3] = PHONE;
    System.arraycopy(extra, 0, args, 4, extra.length);
    return PhoneHmacPrintCommand.run(
        args,
        lines,
        new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
  }

  private String out() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private String err() {
    return err.toString(StandardCharsets.UTF_8);
  }

  @Test
  void 앱과_같은_정규화와_키로_만든_값을_목록_형식으로만_낸다() throws Exception {
    PhoneHmacs app =
        new PhoneHmacService(
            new VerificationKeys("test-code-key", "test-ticket-key", "test-phone-key"));

    int code =
        run(
            PhoneHmacPrintCommand.read(
                new ByteArrayInputStream(
                    "010-1234-5678\n\n01098765432\n010 1234 5678\n"
                        .getBytes(StandardCharsets.UTF_8))));

    assertThat(code).isZero();
    assertThat(out().strip())
        .isEqualTo(app.phoneHmac("01012345678") + "," + app.phoneHmac("01098765432"));
    assertThat(out()).doesNotContain("1234").doesNotContain("test-phone-key");
    assertThat(err()).isEmpty();
  }

  @Test
  void 형식이_틀린_줄은_줄_번호만_알리고_아무_값도_내지_않는다() {
    int code = run(List.of("01012345678", "02-555-1234"));

    assertThat(code).isEqualTo(2);
    assertThat(out()).isEmpty();
    assertThat(err()).contains("2번째 줄").doesNotContain("555").doesNotContain("01012345678");
  }

  @Test
  void 번호가_없어도_빈_출력으로_끝난다() {
    assertThat(run(List.of())).isZero();
    assertThat(out().strip()).isEmpty();
  }

  @Test
  void 기동_검사와_DB를_띄우지_않아_허용_목록이_비거나_DB가_없어도_돈다() {
    // 운영 문자 기동 검사(SmsModeGuard)는 solapi에 허용 목록이 없으면 시작을 막는다. 이 명령은 그 검사·DB·웹을 띄우지 않는다
    int code =
        run(
            List.of("01012345678"),
            "--app.sms.mode=solapi",
            "--app.sms.solapi.recipients=team-only",
            "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none");

    assertThat(code).isZero();
    assertThat(out().strip()).matches("[0-9a-f]{64}");
  }

  @Test
  void 키가_없으면_예외_이름만_알리고_실패한다() {
    int code =
        PhoneHmacPrintCommand.run(
            new String[] {PhoneHmacPrintCommand.ARGUMENT, CODE, TICKET, "--app.keys.phone-hmac="},
            List.of("01012345678"),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    assertThat(code).isEqualTo(1);
    assertThat(out()).isEmpty();
    assertThat(err()).doesNotContain("01012345678").doesNotContain("test-code-key");
  }
}
