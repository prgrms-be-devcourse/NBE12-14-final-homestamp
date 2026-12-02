package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.photo.service.PhotoThirdPartyService.EraseOutcome;
import java.io.PrintStream;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 사진 속 다른 사람의 지우기 요청을 운영자가 다루는 일회성 명령(06 PHO-7·7a, OPS-3a, #691). 앱과 같은 이미지·같은 설정(prod는 SSM)으로 돌린다.
 * 관리자 화면·API는 두지 않는다.
 *
 * <ul>
 *   <li>{@value #REQUEST}{@code =<사진 ID>}: 요청을 받았다고 올린 측에 알린다({@code PHOTO_ERASE_REQUESTED}). 받은 날은
 *       팀 작업 대장에 적는다
 *   <li>{@value #ERASE}{@code =<사진 ID>} {@value #OPERATOR}{@code =<담당>} {@value
 *       #REQUESTED_ON}{@code =<받은 날 YYYY-MM-DD>}: 기한({@code photo.third-party.deadline})이 지났으면 파일만
 *       지운다({@code ERASE_PHOTO}, {@code ops:<담당>}, 사유 {@code THIRD_PARTY}). 올린 측에 알린다
 * </ul>
 *
 * <p>다른 운영 명령({@code SmsHoldCommand} 등)은 DB 연결 하나만 띄우지만, 이 명령은 사진 지우기를 앱과 같은 서비스 코드(pipeline·아웃박스)로
 * 해야 해서(OPS-3a, SQL로 고치는 길 없음) 앱 문맥을 띄운다. 웹 서버와 예약 작업({@code app.scheduling.enabled=false})은 켜지
 * 않는다.
 *
 * <p>{@value #PREFIX}로 시작하는 인자가 하나라도 있으면 앱을 띄우지 않고 이 명령으로 본다. 인자는 이 명령의 것만 받는다. {@code
 * --spring.datasource.url=…} 같은 인자가 섞이면 다른 DB를 다루고도 0으로 끝날 수 있어 앱 문맥을 띄우기 전에 종료 2다({@code
 * SmsHoldCommand}와 같은 규칙).
 *
 * <p>종료 코드: 0 성공(같은 담당이 다시 돌린 지우기 포함), 3 바꿀 것이 없음(기한 전·이미 지운 사진), 4 없는 사진, 5 요청 알림을 남길 수 없음, 2 인자
 * 오류, 1 그 밖의 오류. 번호·이름·비밀값은 출력하지 않는다.
 */
public final class PhotoThirdPartyCommand {

  static final String PREFIX = "--photo-third-party";
  public static final String REQUEST = "--photo-third-party-request";
  public static final String ERASE = "--photo-third-party-erase";
  public static final String OPERATOR = "--photo-third-party-operator";
  public static final String REQUESTED_ON = "--photo-third-party-requested-on";

  private static final Set<String> NAMES = Set.of(REQUEST, ERASE, OPERATOR, REQUESTED_ON);

  private PhotoThirdPartyCommand() {}

  /** 이 접두어로 시작하는 인자가 하나라도 있으면 늘 이 명령이다. 잘못 친 이름이 앱 기동(웹·작업자)으로 넘어가지 않게 한다. */
  public static boolean isRequested(String[] args) {
    return Arrays.stream(args).anyMatch(a -> a.startsWith(PREFIX));
  }

  /** 운영 입구. {@code application}은 앱의 시작 클래스다(사진 도메인이 앱 클래스를 직접 읽지 않게 부르는 쪽이 넘김). */
  public static int execute(String[] args, Class<?> application) {
    return compute(args, new String[0], application, System.out, System.err);
  }

  /** 시험만 DB 연결 인자를 더한다({@code extraArgs}). 운영 입구({@link #execute})는 늘 빈 배열이다. */
  static int compute(
      String[] args, String[] extraArgs, Class<?> application, PrintStream out, PrintStream err) {
    Command command;
    try {
      command = parse(args);
    } catch (IllegalArgumentException e) {
      err.println(e.getMessage());
      err.println(usage());
      return 2;
    }
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(application)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties("app.scheduling.enabled=false", "logging.level.root=WARN")
            .run(extraArgs)) {
      PhotoThirdPartyService service = context.getBean(PhotoThirdPartyService.class);
      if (command.erase()) {
        EraseOutcome outcome =
            service.eraseAfterDeadline(
                command.photoId(), command.operator(), command.requestedOn());
        if (!outcome.erased()) {
          out.println("기한 전이라 지우지 않았어요. 지울 수 있는 시각: " + outcome.dueAt());
          return 3;
        }
        out.println(
            (outcome.replayed() ? "이미 이 담당이 지웠어요: " : "지움: ")
                + command.photoId()
                + " ops:"
                + command.operator());
        return 0;
      }
      if (!service.notifyRequested(command.photoId())) {
        out.println("올린 측이 활동 중인 회원이 아니라 알리지 못했어요: " + command.photoId());
        return 5;
      }
      out.println("올린 측에 요청 알림을 남겼어요: " + command.photoId());
      return 0;
    } catch (BusinessException e) {
      if (e.errorCode() == ErrorCode.NOT_FOUND) {
        err.println("사진이 없어요: " + command.photoId());
        return 4;
      }
      if (e.errorCode() == ErrorCode.ALREADY_ERASED) {
        out.println("이미 지운 사진이라 바꾸지 않았어요: " + command.photoId());
        return 3;
      }
      err.println("처리하지 못했어요: " + e.errorCode());
      return 1;
    } catch (RuntimeException e) {
      err.println("처리하지 못했어요(바뀐 것 없음): " + e.getClass().getSimpleName());
      return 1;
    }
  }

  record Command(boolean erase, UUID photoId, String operator, LocalDate requestedOn) {}

  /** 인자를 읽는다. 앱 문맥을 띄우기 전에 틀린 것을 모두 거른다. */
  static Command parse(String[] args) {
    Map<String, String> values = new HashMap<>();
    for (String arg : args) {
      int eq = arg.indexOf('=');
      String name = eq < 0 ? arg : arg.substring(0, eq);
      if (!NAMES.contains(name) || eq < 0) {
        throw new IllegalArgumentException("모르는 인자예요: " + name);
      }
      if (values.putIfAbsent(name, arg.substring(eq + 1)) != null) {
        throw new IllegalArgumentException("같은 인자를 두 번 넣었어요: " + name);
      }
    }
    boolean request = values.containsKey(REQUEST);
    boolean erase = values.containsKey(ERASE);
    if (request == erase) {
      throw new IllegalArgumentException(REQUEST + "와 " + ERASE + " 가운데 하나만 넣어 주세요");
    }
    if (request) {
      if (values.size() != 1) {
        throw new IllegalArgumentException(REQUEST + "는 다른 인자 없이 돌려요");
      }
      return new Command(false, photoId(values.get(REQUEST)), null, null);
    }
    String operator = values.get(OPERATOR);
    String requestedOn = values.get(REQUESTED_ON);
    if (values.size() != 3 || operator == null || requestedOn == null) {
      throw new IllegalArgumentException(
          ERASE + "에는 " + OPERATOR + "와 " + REQUESTED_ON + "만 함께 넣어요");
    }
    if (!PhotoThirdPartyService.validOperator(operator)) {
      throw new IllegalArgumentException(PhotoThirdPartyService.OPERATOR_RULE);
    }
    try {
      return new Command(true, photoId(values.get(ERASE)), operator, LocalDate.parse(requestedOn));
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException(REQUESTED_ON + "는 YYYY-MM-DD로 적어 주세요");
    }
  }

  private static UUID photoId(String value) {
    try {
      return UUID.fromString(value);
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("사진 ID가 올바르지 않아요");
    }
  }

  private static String usage() {
    return "사용: "
        + REQUEST
        + "=<사진 ID> 또는 "
        + ERASE
        + "=<사진 ID> "
        + OPERATOR
        + "=<GitHub 아이디> "
        + REQUESTED_ON
        + "=<받은 날 YYYY-MM-DD>";
  }
}
