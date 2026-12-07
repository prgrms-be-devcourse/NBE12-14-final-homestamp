package com.chilsuitjo.back.notification.repository;

import com.chilsuitjo.back.notification.dto.DeliveryQuery;
import com.chilsuitjo.back.notification.dto.SmsMessage;
import com.chilsuitjo.back.notification.dto.SmsSendResult;
import com.chilsuitjo.back.notification.rule.DeliveryOutcome;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 솔라피 문자 발송기(NOTI-11, {@code app.sms.mode=solapi}). 업체 응답을 {@link SmsSendResult}·{@link
 * DeliveryOutcome}으로만 바꾸고 통지·아웃박스·요청 상태는 건드리지 않는다(그것은 {@code OutboxWorker}·{@code
 * DeliveryResultPoller}가 한다).
 *
 * <p>보내기({@link SolapiClient} 구분을 따름):
 *
 * <ul>
 *   <li>접수 → {@code SENT}(메시지 ID)
 *   <li>받았는지 모름(시간 초과·5xx·요청 전체 4xx 등) → {@code UNKNOWN}(보낸 것으로 보고 다시 보내지 않음). 요청 전체 4xx는 접수하지 않았다는
 *       공식 근거가 없어 여기 둔다. 기다림은 전달·열람 증거가 있어야 시작하므로 상대 미확인으로 몰지 않는다
 *   <li>받는 번호 탓으로 확인한 거절(수신번호 형식·080 수신 거부) → {@code REJECTED}
 *   <li>나가지 않음(연결 실패)·호출 한도(429)·등록 실패({@code failedMessageList}의 계정·발신번호·모르는 코드, 공식 문서 "발송되지 않은
 *       메시지") → {@code RETRY}. 계정·잔액·발신번호 문제는 받는 사람의 실패가 아니라서 통지를 바로 실패로 두지 않는다. 다만 지금 계약에는 이 경우만의
 *       결과가 없어 고치지 않으면 다시 시도 기한(3일)이 지나 결국 실패가 된다(A에 전달한 미정)
 * </ul>
 *
 * <p>결과 조회: 메시지 ID가 있는 문자만 업체에 묻는다(메시지 ID 없이 보낸 문자는 {@link #findMessageIds}로 먼저 찾는다). 4000이면 {@code
 * DELIVERED}, 3000을 뺀 3xxx와 공식 표의 발송불가 2xxx({@link #PLATFORM_REJECTED_CODES})는 실패다(보내지 못한 사실, 받는 사람
 * 탓이 아닌 코드는 error 로그). 실패는 원인에 따라 {@link #failed}로 나눈다: 확인된 운영 원인 {@code FAILED_OPERATIONAL}, 확인되지
 * 않은 운영 원인 {@code FAILED_OPERATIONAL_SUSPECTED}, 그 밖 {@code FAILED}(#588, 통지의 {@code
 * failure_cause}로 남아 다시 보내기 횟수와 "문자가 가지 않음"에 쓰임). 2000(발송대기: 잔액·한도로 보류)·3000·표에 없는 2xxx·1xxx와 찾지 못한
 * 것과 메시지 ID가 없는 것은 {@code NONE}(04 4-2, {@link DeliveryOutcome}). 업체가 돌려준 사용자 정의 칸의 묶음 ID가 묻는 묶음과
 * 다르면 그 결과를 쓰지 않는다(다른 문자의 결과로 기다림을 시작하지 않게).
 */
@Component
@ConditionalOnProperty(name = "app.sms.mode", havingValue = "solapi")
public class SolapiSmsGateway implements SmsGateway {

  private static final Logger log = LoggerFactory.getLogger(SolapiSmsGateway.class);

  /**
   * 결과 조회의 발송 실패 가운데 받는 사람 탓이 아닌 코드(공식 문서 msgstatus): 연동처 서버 오류(3012), 발신번호 형식(3013), 알 수 없는 메시지
   * 상태(3014), 서버 오류(3024), Unknown Code(3048), 변작된 발신번호(3059), 변작으로 등록된 발신번호(3112).
   */
  static final Set<String> OPERATIONAL_RESULT_CODES =
      Set.of("3012", "3013", "3014", "3024", "3048", "3059", "3112");

  /**
   * 결과 조회의 발송불가(2xxx, 2000 제외) 가운데 공식 상태 코드 표에 있는 것. 공식 안내: "이통사 전달 전 플랫폼 내부 검증 단계에서 발송이 실패한
   * 경우"(guides/message-status-codes 발송불가(2XXX)), "검증 단계에서 발송이 실패하는 경우, 상태코드 (2XXX)로 반환되며 발송은 진행되지
   * 않습니다"(message-processing). 그래서 그 문자는 실패다. 2000은 잔액·하루 한도로 보류된 발송대기라 결과 없음이고, 표에 없는 2xxx는 뜻을 몰라
   * 결과 없음으로 둔다.
   */
  static final Set<String> PLATFORM_REJECTED_CODES =
      Set.of("2011", "2012", "2024", "2025", "2061", "2062", "2064", "2065", "2230", "2254");

  /**
   * 발송불가 가운데 받는 사람이 수신을 거부한 것(080 무료수신거부). 2065(발신자에 의해 수신거부됨)는 받는 사람이 아니라 보내는 쪽 목록에 걸린 것으로 보고
   * 뺀다(#588 D 해석, 앱의 수신 거부는 솔라피 목록에 넣지 않음). 나머지는 계정·발신번호·형식·업체 원인이라 운영자가 알아야 한다.
   */
  private static final Set<String> RECIPIENT_REJECTED_CODES = Set.of("2061");

  /**
   * 운영 원인 실패(#588 코드 표 7273398225, A 확인 7276769316): 안 갔다는 공식 묶음 문장(3xxx "발송 실패(환급 대상)", 2xxx "발송은
   * 진행되지 않습니다")과 우리 탓이라는 뜻(발신번호·계정·잔액·업체 서버)이 둘 다 있는 코드. 근거 페이지: message-processing(2026.04.30),
   * message-status-codes(2026.09.17), msgstatus(2026.03.25). 공식 문서가 바뀌면 다시 본다.
   */
  static final Set<String> OPERATIONAL_CODES =
      Set.of("3012", "3013", "3024", "3059", "3112", "2024", "2025", "2062", "2230");

  /**
   * 운영 원인으로 읽히지만 확인되지 않은 코드: KISA 신고 차단(2064, 주체 없음), 플랫폼 내부 스팸(2254), 발신자에 의해 수신거부됨(2065, "우리 솔라피
   * 계정의 수신거부 목록"은 D 해석). 문자가 가지 않음(⑤)의 근거에서만 뺀다.
   */
  static final Set<String> OPERATIONAL_SUSPECTED_CODES = Set.of("2064", "2254", "2065");

  /** 운영 원인 실패 수(코드 묶음만: operational·suspected). 1건이라도 오면 운영자가 보고 전체 보류를 건다(런북, 자동 보류 없음). */
  private static final String OPERATIONAL_FAILED = "homestamp.sms.delivery.operational_failed";

  /** 보낸 시각 뒤로 찾는 여유(서버가 적은 보낸 시각은 복구 시각이라 실제 호출보다 늦다). */
  static final Duration LOOKUP_AFTER = Duration.ofMinutes(10);

  /**
   * 한 번의 찾기({@link #findMessageIds})가 부르는 목록 쪽 수 상한(여러 문자가 나눠 씀). 쪽마다 응답 제한(prod 3초)이 있어 최악 15초로
   * 조회기의 보호 시간(`app.delivery.poller.protect-for` 2분) 안에 끝나고, 같은 주기의 결과 조회(보통 1쪽)와 두 앱(블루·그린)이 함께
   * 불러도 조회 API 한도(공식 rateLimit 5초당 20회) 아래다. 다 보지 못한 문자는 이번에 찾지 않은 것이고 다음 주기에 다시 찾는다.
   */
  static final int LOOKUP_PAGES_PER_CALL = 5;

  /**
   * 한 문자의 찾기가 쓸 수 있는 쪽 수. 앞 문자 하나가 예산을 다 써 뒤 문자들이 늘 못 찾는 일을 막는다. 하루 한도(전체 40통)로 보면 1일 범위는
   * 1쪽(500통)이면 충분하고, 넘으면 그 문자만 이번에 못 찾는다.
   */
  public static final int LOOKUP_PAGES_PER_MESSAGE = 2;

  /** 찾기 범위 앞쪽 설정 이름. 조회기와 조회 진단({@code SmsLookupCheckCommand})이 같은 값을 읽는다. */
  public static final String LOOKBACK = "app.sms.solapi.batch-lookup.lookback";

  /** {@link #LOOKBACK}이 없을 때의 값. */
  public static final Duration DEFAULT_LOOKBACK = Duration.ofDays(1);

  /** 묶음 ID로 찾는 범위: 보낸 시각 앞 {@code lookback}부터 뒤 {@link #LOOKUP_AFTER}까지. */
  public record LookupWindow(Instant from, Instant to) {}

  /**
   * 한 문자를 찾을 범위. 조회기({@link #findMessageIds})와 조회 진단이 이 하나를 같이 써서, 진단이 실제 조회기와 같은 범위를 본다(값을 복사하지
   * 않음, #686 진단 계약).
   */
  public static LookupWindow lookupWindow(Instant sentAt, Duration lookback) {
    return new LookupWindow(sentAt.minus(lookback), sentAt.plus(LOOKUP_AFTER));
  }

  /** 한 번의 찾기 예산({@link #LOOKUP_PAGES_PER_CALL}쪽). 조회기와 조회 진단이 같은 크기를 쓴다. */
  public static SolapiClient.PageBudget newLookupBudget() {
    return new SolapiClient.PageBudget(LOOKUP_PAGES_PER_CALL);
  }

  /** 429를 받으면 찾기를 쉬는 시간. {@code x-retry-after}가 있으면 그 값이되 이 범위로 묶는다(없으면 최소값, 한도 창이 5초). */
  static final Duration PAUSE_MIN = Duration.ofSeconds(5);

  static final Duration PAUSE_MAX = Duration.ofMinutes(1);

  private final SolapiClient client;
  private final boolean batchLookup;
  private final Duration lookback;
  private final MeterRegistry meters;

  /** 이 시각 전에는 찾지 않는다(429 뒤 쉬기). 결과 조회는 막지 않는다. */
  private final AtomicReference<Instant> lookupPausedUntil = new AtomicReference<>(Instant.MIN);

  public SolapiSmsGateway(SolapiClient client) {
    this(client, false, DEFAULT_LOOKBACK);
  }

  public SolapiSmsGateway(SolapiClient client, MeterRegistry meters) {
    this(client, false, DEFAULT_LOOKBACK, meters);
  }

  SolapiSmsGateway(SolapiClient client, boolean batchLookup, Duration lookback) {
    this(client, batchLookup, lookback, new SimpleMeterRegistry());
  }

  /**
   * @param batchLookup 메시지 ID 없이 보낸 문자를 묶음 ID로 찾을지(OPS-1). 쿼리 이름·형식은 공식 문서로 확인했고, 문서에 없는 업체
   *     동작({@link SolapiClient#START_DATE})을 실제 업체로 확인한 뒤에만 켠다
   * @param lookback 보낸 시각 앞으로 찾는 범위. 복구는 통지의 보낸 시각을 실제 업체 호출(줄을 가져간 때)이 아니라 <b>복구한 때</b>로 적는다. 둘의
   *     차이는 {@code stale-after}(10분)에 앱이 멈춰 있던 시간을 더한 것이라, 그 합이 이 값보다 길면 실제 문자가 범위 밖이라 찾지 못한다(지금처럼
   *     기한 뒤 실패)
   * @param meters 찾기 결과별 문자 수({@code homestamp.sms.lookup}, {@code result}:
   *     found·none·multiple·incomplete·failed· rate_limited·paused·skipped): 같은 문자를 매 주기 못 찾는지 운영에서
   *     본다
   */
  @Autowired
  public SolapiSmsGateway(
      SolapiClient client,
      @Value("${app.sms.solapi.batch-lookup.enabled:false}") boolean batchLookup,
      @Value("${" + LOOKBACK + ":1d}") Duration lookback,
      MeterRegistry meters) {
    if (lookback == null || lookback.isNegative() || lookback.isZero()) {
      throw new IllegalArgumentException("app.sms.solapi.batch-lookup.lookback은 0보다 커야 해요");
    }
    this.client = client;
    this.batchLookup = batchLookup;
    this.lookback = lookback;
    this.meters = meters;
  }

  /** 찾을 문자 {@code n}통의 결과를 센다(문자 단위, 묶음 ID·번호 없음). */
  private void count(String result, int n) {
    if (n > 0) {
      meters.counter("homestamp.sms.lookup", "result", result).increment(n);
    }
  }

  @Override
  public SmsSendResult send(SmsMessage message) {
    SolapiClient.SendOutcome outcome =
        client.send(
            message.phone(),
            message.text(),
            Map.of(SolapiClient.BATCH_FIELD, message.batchLeadId().toString()));
    return switch (outcome) {
      case SolapiClient.Accepted accepted -> SmsSendResult.sent(accepted.messageId());
      case SolapiClient.Unknown unknown -> SmsSendResult.unknown();
      case SolapiClient.NotSent notSent -> SmsSendResult.notSent();
      case SolapiClient.OutOfScope outOfScope -> SmsSendResult.suppressed();
      case SolapiClient.Refused refused ->
          switch (refused.kind()) {
            case MESSAGE -> SmsSendResult.rejected();
            case CONFIG -> SmsSendResult.held();
            case ACCOUNT, RATE_LIMITED -> SmsSendResult.retry();
          };
    };
  }

  @Override
  public Map<UUID, DeliveryOutcome> queryResults(List<DeliveryQuery> queries) {
    List<String> ids =
        queries.stream()
            .map(DeliveryQuery::providerMessageId)
            .filter(id -> id != null && !id.isBlank())
            .distinct()
            .toList();
    Map<String, SolapiClient.ListedMessage> found;
    try {
      found = ids.isEmpty() ? Map.of() : client.list(ids);
    } catch (SolapiClient.RateLimited e) {
      // 결과 조회가 한도에 걸렸으면 찾기도 쉬어 한도를 더 쓰지 않는다. 결과 조회 실패는 지금처럼 예외다
      pauseLookups(e.retryAfter());
      throw e;
    }
    long missing = ids.stream().filter(id -> !found.containsKey(id)).count();
    if (missing > 0) {
      // 물은 문자가 업체 목록에 없다: 접수 직후 반영 전이면 다음 주기에 나오지만, 계속되면 조회 모양·계정을 본다(2026-12-07 조회 형식 결함은
      // 이 구분이 없어 오류 없이 결과 없음으로만 보였다). 개수만 남긴다(ID·번호 없음)
      log.warn("솔라피 결과 조회에서 물은 문자 일부가 목록에 없어 결과 없음으로 둠: asked={}, missing={}", ids.size(), missing);
    }
    Map<UUID, DeliveryOutcome> results = new LinkedHashMap<>();
    Map<String, Integer> unknownCodes = new TreeMap<>();
    for (DeliveryQuery query : queries) {
      String id = query.providerMessageId();
      // 메시지 ID가 없는 문자는 결과 없음이다. 찾기는 조회기가 이 조회 전에 따로 부른다({@link #findMessageIds}, OPS-1)
      results.put(
          query.batchLeadId(),
          id == null || id.isBlank()
              ? DeliveryOutcome.NONE
              : counted(outcome(query, found.get(id), unknownCodes)));
    }
    if (!unknownCodes.isEmpty()) {
      // 결과 없음은 다음 주기에 다시 묻는다. 문자마다 남기면 3일 동안 같은 줄이 쌓여 한 번의 조회에 코드별 개수 한 줄만 남긴다(ID·번호 없음)
      log.error("솔라피 결과가 접수 중·처리 중 오류인데 뜻을 몰라 결과 없음으로 둠(계정·발신번호 확인): codes={}", unknownCodes);
    }
    return results;
  }

  /**
   * 메시지 ID 없이 보낸 문자(결과 모름, OPS-1)의 메시지 ID를 찾는다. 켜져 있으면 보낸 시각 앞 {@code lookback}부터 뒤 10분까지의 목록에서 사용자
   * 정의 칸의 묶음 ID가 똑같은 문자가 <b>정확히 한 통</b>일 때만 그 메시지 ID를 담는다. 없음·여럿·다 보지 못함·조회 실패는 담지 않는다(확실한 미발송으로 보지
   * 않음). 결과(전달됨·실패)는 여기서 정하지 않고, 조회기가 이 ID를 저장한 뒤 지금의 결과 조회로 묻는다.
   *
   * <p>한 번에 {@link #LOOKUP_PAGES_PER_CALL}쪽, 한 문자에 {@link #LOOKUP_PAGES_PER_MESSAGE}쪽까지만 부른다. 다 보지
   * 못한 문자는 건너뛰고, 한 문자의 찾기가 실패하면 이번 찾기를 멈춘다(장애 때 호출을 늘리지 않음). 429면 {@code x-retry-after} 동안 찾지 않는다.
   * 예외를 던지지 않는다.
   */
  @Override
  public Map<UUID, String> findMessageIds(List<DeliveryQuery> queries) {
    if (!batchLookup || queries.isEmpty()) {
      return Map.of();
    }
    // 찾을 문자(메시지 ID가 없고 보낸 시각을 알고 같은 묶음은 한 번). 지표는 모두 이 문자마다 한 번 센다
    List<DeliveryQuery> targets = new ArrayList<>();
    Set<UUID> seen = new HashSet<>();
    for (DeliveryQuery query : queries) {
      if ((query.providerMessageId() == null || query.providerMessageId().isBlank())
          && query.sentAt() != null
          && seen.add(query.batchLeadId())) {
        targets.add(query);
      }
    }
    if (targets.isEmpty()) {
      return Map.of();
    }
    if (client.clock().instant().isBefore(lookupPausedUntil.get())) {
      count("paused", targets.size());
      return Map.of();
    }
    SolapiClient.PageBudget budget = newLookupBudget();
    Map<UUID, String> found = new LinkedHashMap<>();
    int tried = 0;
    for (DeliveryQuery query : targets) {
      if (budget.exhausted() || Thread.currentThread().isInterrupted()) {
        break;
      }
      tried++;
      List<SolapiClient.ListedMessage> matches;
      try {
        LookupWindow window = lookupWindow(query.sentAt(), lookback);
        matches =
            client.findByBatch(
                query.batchLeadId().toString(),
                window.from(),
                window.to(),
                budget,
                LOOKUP_PAGES_PER_MESSAGE);
      } catch (SolapiClient.Incomplete e) {
        // 장애가 아니라 이번에 다 보지 못한 것: 이 문자만 건너뛰고 남은 예산으로 다음 문자를 찾는다
        log.warn("메시지 ID 없는 문자의 목록을 정한 쪽 수 안에 다 보지 못해 이번에는 찾지 않음: batch={}", query.batchLeadId());
        count("incomplete", 1);
        continue;
      } catch (SolapiClient.RateLimited e) {
        pauseLookups(e.retryAfter());
        log.warn("메시지 ID 없는 문자 찾기가 호출 한도에 걸려 쉼(결과 조회는 계속)");
        count("rate_limited", 1);
        break;
      } catch (RuntimeException e) {
        log.warn("메시지 ID 없는 문자를 묶음 ID로 찾지 못해 이번 찾기를 멈춤: error={}", e.getMessage());
        count("failed", 1);
        break;
      }
      List<String> ids =
          matches.stream()
              .map(SolapiClient.ListedMessage::messageId)
              .filter(id -> id != null && !id.isBlank())
              .distinct()
              .toList();
      if (ids.size() == 1) {
        found.put(query.batchLeadId(), ids.getFirst());
        count("found", 1);
      } else {
        count(ids.isEmpty() ? "none" : "multiple", 1);
        log.warn(
            "메시지 ID 없는 문자를 묶음 ID로 {}통 찾아 쓰지 않음(정확히 한 통만 씀): batch={}",
            ids.size(),
            query.batchLeadId());
      }
    }
    // 예산·한도·실패로 이번에 시도하지 못한 문자(다음 주기에 다시 찾음). 같은 문자가 매 주기 밀리는지 본다
    count("skipped", targets.size() - tried);
    return found;
  }

  private void pauseLookups(Duration retryAfter) {
    Duration pause = retryAfter == null ? PAUSE_MIN : retryAfter;
    if (pause.compareTo(PAUSE_MIN) < 0) {
      pause = PAUSE_MIN;
    }
    if (pause.compareTo(PAUSE_MAX) > 0) {
      pause = PAUSE_MAX;
    }
    Instant until = client.clock().instant().plus(pause);
    // 동시에 받은 429 가운데 더 긴 쉬기를 남긴다(짧은 값으로 덮지 않음)
    lookupPausedUntil.accumulateAndGet(until, (a, b) -> a.isAfter(b) ? a : b);
  }

  /**
   * 운영 원인 실패를 묶음별로 센다(번호·ID 없음). 조회한 때 세므로, 결과를 적기 전에 작업자가 바뀌거나 저장이 실패해 다음 판에 다시 물으면 같은 문자를 한 번 더 셀
   * 수 있다(경보는 "1이라도 늘면 본다"라 영향 없음).
   */
  private DeliveryOutcome counted(DeliveryOutcome outcome) {
    if (outcome == DeliveryOutcome.FAILED_OPERATIONAL) {
      meters.counter(OPERATIONAL_FAILED, "cause", "operational").increment();
    } else if (outcome == DeliveryOutcome.FAILED_OPERATIONAL_SUSPECTED) {
      meters.counter(OPERATIONAL_FAILED, "cause", "suspected").increment();
    }
    return outcome;
  }

  private static DeliveryOutcome outcome(
      DeliveryQuery query, SolapiClient.ListedMessage message, Map<String, Integer> unknownCodes) {
    if (message == null) {
      return DeliveryOutcome.NONE;
    }
    if (message.batchLeadId() != null
        && !message.batchLeadId().equals(query.batchLeadId().toString())) {
      log.warn("솔라피 결과의 묶음 ID가 달라 쓰지 않음: batch={}", query.batchLeadId());
      return DeliveryOutcome.NONE;
    }
    String code = message.statusCode();
    if ("4000".equals(code)) {
      return DeliveryOutcome.DELIVERED;
    }
    if (code != null && code.length() == 4 && code.startsWith("3") && !"3000".equals(code)) {
      // 공식 처리 가이드: 3xxx는 발송 실패(환급 대상)다. 보내지 못했다는 사실이라 원인과 상관없이 실패로 적는다. 다만 발신번호·업체
      // 서버·알 수 없는 상태처럼 받는 사람 탓이 아닌 원인은 운영자가 알아야 해서 따로 남긴다. 원인 나누기는 {@link #failed}(#588)
      if (OPERATIONAL_RESULT_CODES.contains(code)) {
        log.error("솔라피 발송 실패의 원인이 받는 사람이 아님(설정·업체 확인): code={}", code);
      }
      return failed(code);
    }
    if (PLATFORM_REJECTED_CODES.contains(code)) {
      // 원인 나누기는 {@link #failed}(#588). 실패가 기록되면 더 묻지 않아 이 로그는 보통 문자마다 한 번이다(기록 전에 작업자가 바뀌면 다시 셀 수
      // 있음)
      if (!RECIPIENT_REJECTED_CODES.contains(code)) {
        log.error("솔라피가 이통사 전달 전 발송불가로 끝냄(계정·발신번호·형식 확인): code={}", code);
      }
      return failed(code);
    }
    if (code != null
        && code.length() == 4
        && (code.startsWith("1") || code.startsWith("2"))
        && !"2000".equals(code)) {
      // 표에 없는 2xxx와 접수 뒤 조회의 1xxx는 끝난 실패인지 공식 근거가 없어 결과 없음으로 둔다(전달 확인 기한에 실패, 04 6장)
      unknownCodes.merge(code, 1, Integer::sum);
    }
    return DeliveryOutcome.NONE;
  }

  /** 끝난 실패 코드의 원인 나누기(#588). 확인된 운영 원인·확인되지 않은 운영 원인·그 밖(받는 사람 탓, 상태를 모름 3014·3048, 2011·2012). */
  static DeliveryOutcome failed(String code) {
    if (OPERATIONAL_CODES.contains(code)) {
      return DeliveryOutcome.FAILED_OPERATIONAL;
    }
    if (OPERATIONAL_SUSPECTED_CODES.contains(code)) {
      return DeliveryOutcome.FAILED_OPERATIONAL_SUSPECTED;
    }
    return DeliveryOutcome.FAILED;
  }
}
