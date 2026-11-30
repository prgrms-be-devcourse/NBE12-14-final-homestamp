package com.chilsuitjo.back.auth.service;

import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * 운영 문자 허용 목록({@code app.sms.solapi.allowlist}, #588·#635) 값을 만드는 일회성 명령 {@value #ARGUMENT}. 표준 입력의
 * 번호를 한 줄에 하나씩 받아, 앱과 같은 키({@code app.keys.phone-hmac}, prod는 SSM)·같은 정규화({@code
 * PhoneNumber.normalize})·같은 계산({@link PhoneHmacService})으로 번호 HMAC을 만들고 목록 형식(쉼표로 이은 한 줄)으로만 출력한다.
 *
 * <ul>
 *   <li>번호는 명령행 인자로 받지 않는다(셸 기록·프로세스 목록에 남지 않게). 터미널이면 화면에 보이지 않게 받고, 빈 줄에서 끝낸다
 *   <li>웹 서버·작업자·DB 연결·자동 설정을 띄우지 않는다: 키 두 부품({@link VerificationKeys}, {@link PhoneHmacService})만
 *       만든다. 기동 검사({@code SmsModeGuard} 등)도 돌지 않아 허용 목록이 비어 있어도 실행된다. 업체도 부르지 않는다
 *   <li>번호·키는 출력·오류·로그에 남기지 않는다. 형식이 틀린 줄은 줄 번호만 알리고, 그때는 아무 값도 출력하지 않는다(일부만 담긴 목록이 쓰이지 않게)
 *   <li>종료 코드: 0 성공(번호가 없으면 빈 출력), 2 형식이 틀린 줄, 1 그 밖(키 없음·설정 읽기 실패, 예외 이름만 알림)
 * </ul>
 */
public final class PhoneHmacPrintCommand {

  public static final String ARGUMENT = "--print-phone-hmac";

  private PhoneHmacPrintCommand() {}

  /** 이 이름으로 시작하는 인자가 하나라도 있으면 늘 이 명령이다. 잘못 친 이름이 앱 기동(웹·작업자·DB)으로 넘어가지 않게 한다. */
  public static boolean isRequested(String[] args) {
    return Arrays.stream(args).anyMatch(a -> a.startsWith(ARGUMENT));
  }

  /** 운영에서 부르는 입구. */
  public static int execute(String[] args) {
    return execute(args, System.console(), System.out, System.err);
  }

  /**
   * 번호는 화면에 보이지 않게 받을 수 있는 터미널({@link Console#readPassword})에서만 읽는다. 터미널이 없으면(파이프·`-it` 없는 컨테이너)
   * 번호를 읽기 전에 종료 2다: 표준 입력 파이프로 넣으면 번호가 셸 기록·파일·화면에 남을 수 있다. 인자 검사도 번호를 읽기 전에 한다.
   */
  static int execute(String[] args, Console console, PrintStream out, PrintStream err) {
    if (args.length != 1 || !args[0].equals(ARGUMENT)) {
      return run(args, List.of(), out, err);
    }
    // JDK 22부터 System.console()은 입력이 파이프여도 null이 아닐 수 있다. 실제 터미널인지까지 본다
    if (console == null || !console.isTerminal()) {
      err.println("화면에 보이지 않게 입력할 수 있는 터미널이 필요해요(docker run -it). 번호를 읽지 않았어요");
      return 2;
    }
    List<String> lines = new ArrayList<>();
    err.println("번호를 한 줄에 하나씩 넣고 빈 줄에서 끝내요(화면에 보이지 않음)");
    while (true) {
      char[] line = console.readPassword();
      if (line == null || line.length == 0) {
        break;
      }
      lines.add(new String(line));
      Arrays.fill(line, ' ');
    }
    return run(args, lines, out, err);
  }

  static List<String> read(InputStream in) throws IOException {
    BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    List<String> lines = new ArrayList<>();
    for (String line = reader.readLine(); line != null; line = reader.readLine()) {
      lines.add(line);
    }
    return lines;
  }

  /**
   * 인자는 {@value #ARGUMENT} 하나만 받는다. 다른 인자(키·설정 위치 등)를 Spring으로 넘기면 앱과 다른 키로 계산한 값이 조용히 나오고 키가 셸 기록에
   * 남으므로 종료 2로 거절한다. 키는 앱과 같은 곳(prod는 SSM)에서만 읽는다.
   */
  static int run(String[] args, List<String> lines, PrintStream out, PrintStream err) {
    if (args.length != 1 || !args[0].equals(ARGUMENT)) {
      err.println(ARGUMENT + " 하나만 받아요(다른 인자 없이). 번호는 표준 입력으로 넣어요");
      return 2;
    }
    return compute(new String[0], lines, out, err);
  }

  /** 시험만 키 인자를 더한다({@code extraArgs}). 운영 입구({@link #run})는 늘 빈 배열이다. */
  static int compute(String[] extraArgs, List<String> lines, PrintStream out, PrintStream err) {
    if (lines.stream().allMatch(String::isBlank)) {
      // 빈 목록을 SSM에 넣으면 앱이 시작하지 않는다. 넣기 전에 알게 한다
      err.println("번호가 없어요. 아무것도 출력하지 않았어요");
      return 2;
    }
    // 명령줄 인자는 yml보다 앞서므로 로그 끄기를 여기에 둔다. 나중에 부품에 로그가 생겨도 번호가 새지 않게 프로젝트 패키지도 끈다
    String[] springArgs = new String[extraArgs.length + 2];
    springArgs[0] = "--logging.level.root=OFF";
    springArgs[1] = "--logging.level.com.chilsuitjo=OFF";
    System.arraycopy(extraArgs, 0, springArgs, 2, extraArgs.length);
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(Keys.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .run(springArgs)) {
      PhoneHmacs hmacs = context.getBean(PhoneHmacs.class);
      Set<String> values = new LinkedHashSet<>();
      for (int i = 0; i < lines.size(); i++) {
        String line = lines.get(i);
        if (line.isBlank()) {
          continue;
        }
        try {
          values.add(hmacs.phoneHmac(line));
        } catch (BusinessException e) {
          err.println((i + 1) + "번째 줄이 휴대폰 번호 형식이 아니에요. 아무것도 출력하지 않았어요");
          return 2;
        }
      }
      out.println(String.join(",", values));
      return 0;
    } catch (RuntimeException e) {
      err.println("번호 HMAC을 만들지 못했어요: " + e.getClass().getSimpleName());
      return 1;
    }
  }

  /** 키 두 부품만. 컴포넌트 검색·자동 설정을 하지 않는다. */
  @Configuration(proxyBeanMethods = false)
  @Import({VerificationKeys.class, PhoneHmacService.class})
  static class Keys {}
}
