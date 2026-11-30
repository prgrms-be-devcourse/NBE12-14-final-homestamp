package com.chilsuitjo.back.auth.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.service.PhoneHmacs;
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

  /** 시험 키를 더해 계산한다(운영 입구는 키 인자를 받지 않음). */
  private int run(List<String> lines, String... extra) {
    String[] args = new String[3 + extra.length];
    args[0] = CODE;
    args[1] = TICKET;
    args[2] = PHONE;
    System.arraycopy(extra, 0, args, 3, extra.length);
    return PhoneHmacPrintCommand.compute(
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
  void 앱과_같은_정규화와_키로_만든_값을_목록_형식으로만_낸다() {
    PhoneHmacs app =
        new PhoneHmacService(
            new VerificationKeys("test-code-key", "test-ticket-key", "test-phone-key"));

    int code = run(List.of("010-1234-5678", "", "01098765432", "010 1234 5678"));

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
  void 번호가_없으면_빈_목록을_내지_않고_종료_2다() {
    assertThat(run(List.of())).isEqualTo(2);
    assertThat(run(List.of("", "  "))).isEqualTo(2);
    assertThat(out()).isEmpty();
    assertThat(err()).contains("번호가 없어요");
  }

  @Test
  void 숨김_입력_터미널이_없으면_번호를_읽기_전에_종료_2다() {
    int code =
        PhoneHmacPrintCommand.execute(
            new String[] {PhoneHmacPrintCommand.ARGUMENT},
            null,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    assertThat(code).isEqualTo(2);
    assertThat(out()).isEmpty();
    assertThat(err()).contains("터미널이 필요해요");
    // 인자가 틀리면 터미널 확인보다 먼저 인자로 거절한다
    assertThat(
            PhoneHmacPrintCommand.execute(
                new String[] {PhoneHmacPrintCommand.ARGUMENT, "--app.keys.phone-hmac=x"},
                null,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8)))
        .isEqualTo(2);
    assertThat(err()).contains("하나만 받아요");
    // 다른 일회성 명령과 섞어도(#639 --sms-hold-*) 번호를 읽기 전에 거절한다
    assertThat(
            PhoneHmacPrintCommand.execute(
                new String[] {PhoneHmacPrintCommand.ARGUMENT, "--sms-hold-status"},
                null,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8)))
        .isEqualTo(2);
  }

  @Test
  void 명령_인자_하나_밖의_인자는_키를_읽기_전에_거절한다() {
    for (String[] args :
        List.of(
            new String[] {PhoneHmacPrintCommand.ARGUMENT, "--app.keys.phone-hmac=other"},
            new String[] {PhoneHmacPrintCommand.ARGUMENT, "--spring.config.location=/tmp/x.yml"},
            new String[] {"--print-phone-hmacs"},
            new String[] {PhoneHmacPrintCommand.ARGUMENT, PhoneHmacPrintCommand.ARGUMENT},
            new String[] {})) {
      out.reset();
      assertThat(
              PhoneHmacPrintCommand.run(
                  args,
                  List.of("01012345678"),
                  new PrintStream(out, true, StandardCharsets.UTF_8),
                  new PrintStream(err, true, StandardCharsets.UTF_8)))
          .as(String.join(" ", args))
          .isEqualTo(2);
      assertThat(out()).isEmpty();
    }
    assertThat(err()).doesNotContain("other").doesNotContain("01012345678");
    // 잘못 친 이름도 앱 기동으로 넘어가지 않는다
    assertThat(PhoneHmacPrintCommand.isRequested(new String[] {"--print-phone-hmacs"})).isTrue();
    assertThat(PhoneHmacPrintCommand.isRequested(new String[] {"--migrate"})).isFalse();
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
        PhoneHmacPrintCommand.compute(
            new String[] {CODE, TICKET, "--app.keys.phone-hmac="},
            List.of("01012345678"),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    assertThat(code).isEqualTo(1);
    assertThat(out()).isEmpty();
    assertThat(err()).doesNotContain("01012345678").doesNotContain("test-code-key");
  }
}
