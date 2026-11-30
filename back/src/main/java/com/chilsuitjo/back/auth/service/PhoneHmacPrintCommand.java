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

  public static boolean isRequested(String[] args) {
    return Arrays.asList(args).contains(ARGUMENT);
  }

  /** 운영에서 부르는 입구. 터미널이면 보이지 않게 받는다. */
  public static int execute(String[] args) {
    Console console = System.console();
    if (console != null) {
      List<String> lines = new ArrayList<>();
      System.err.println("번호를 한 줄에 하나씩 넣고 빈 줄에서 끝내요(화면에 보이지 않음)");
      while (true) {
        char[] line = console.readPassword();
        if (line == null || line.length == 0) {
          break;
        }
        lines.add(new String(line));
        Arrays.fill(line, ' ');
      }
      return run(args, lines, System.out, System.err);
    }
    try {
      return run(args, read(System.in), System.out, System.err);
    } catch (IOException e) {
      System.err.println("표준 입력을 읽지 못했어요: " + e.getClass().getSimpleName());
      return 1;
    }
  }

  static List<String> read(InputStream in) throws IOException {
    BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    List<String> lines = new ArrayList<>();
    for (String line = reader.readLine(); line != null; line = reader.readLine()) {
      lines.add(line);
    }
    return lines;
  }

  static int run(String[] args, List<String> lines, PrintStream out, PrintStream err) {
    String[] springArgs =
        Arrays.stream(args).filter(a -> !a.equals(ARGUMENT)).toArray(String[]::new);
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(Keys.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties("logging.level.root=OFF")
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
