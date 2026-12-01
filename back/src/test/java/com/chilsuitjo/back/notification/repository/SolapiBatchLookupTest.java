package com.chilsuitjo.back.notification.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.notification.dto.DeliveryQuery;
import com.chilsuitjo.back.notification.rule.DeliveryOutcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 메시지 ID 없이 보낸 문자(결과 모름)를 묶음 ID로 찾기(OPS-1)를 가짜 솔라피 서버로 본다. 실제 업체를 부르지 않는다. 가짜 서버의 응답 모양은 공식 문서
 * msg-getList(2026-03-25 판)를 따른다: {@code messageList}는 메시지 ID를 키로 하는 객체, 마지막 쪽은 {@code nextKey}가
 * 없거나 null, 각 메시지에 {@code customFields}. 호출 한도는 rateLimit(조회 5초당 20회, 429 {@code TooManyRequests},
 * {@code x-retry-after} 초). 실제 업체로 확인하기 전에는 기본 꺼짐이다.
 */
class SolapiBatchLookupTest {

  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant SENT_AT = Instant.parse("2026-11-30T12:00:00Z");

  private final MockSolapi solapi = new MockSolapi();
  private final UUID batch = UUID.randomUUID();
  private final MovableClock clock = new MovableClock(NOW);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private double counted(String result) {
    return meters.counter("homestamp.sms.lookup", "result", result).count();
  }

  @AfterEach
  void close() {
    solapi.close();
  }

  private SolapiSmsGateway gateway(boolean enabled) {
    SolapiSettings settings =
        new SolapiSettings(
            solapi.baseUrl(),
            "test-key",
            "test-secret",
            "0212345678",
            Duration.ofSeconds(1),
            Duration.ofSeconds(2));
    return new SolapiSmsGateway(
        new SolapiClient(settings, clock), enabled, Duration.ofHours(6), meters);
  }

  private String find(SolapiSmsGateway gateway) {
    return gateway.findMessageIds(List.of(new DeliveryQuery(batch, null, SENT_AT))).get(batch);
  }

  private static String page(String nextKey, String... entries) {
    return "{\"startKey\":null,\"limit\":500,\"messageList\":{"
        + String.join(",", entries)
        + "}"
        + (nextKey == null ? "" : ",\"nextKey\":\"" + nextKey + "\"")
        + "}";
  }

  private static String message(String id, String status, String batchLeadId) {
    return "\""
        + id
        + "\":{\"messageId\":\""
        + id
        + "\",\"statusCode\":\""
        + status
        + "\",\"dateCreated\":\"2026-11-30T11:59:58.000Z\",\"customFields\":{\"batchLeadId\":\""
        + batchLeadId
        + "\"}}";
  }

  @Test
  void 꺼져_있으면_업체를_부르지_않고_찾지_않는다() {
    assertThat(find(gateway(false))).isNull();
    assertThat(solapi.received()).isEmpty();
  }

  @Test
  void 보낸_시각_앞뒤의_좁은_범위를_쪽마다_따라가_묶음_ID가_똑같은_한_통의_ID만_찾는다() {
    String other = UUID.randomUUID().toString();
    solapi.reply(
        SolapiClient.LIST_PATH,
        200,
        page("K2", message("M-other", "4000", other), message("M-near", "4000", batch + "x")));
    // 마지막 쪽은 nextKey가 null이어도 끝이다(공식 문서는 "미포함"과 "null" 둘 다 적음)
    solapi.reply(
        SolapiClient.LIST_PATH,
        200,
        "{\"startKey\":\"K2\",\"limit\":500,\"nextKey\":null,\"messageList\":{"
            + message("M-ours", "3000", batch.toString())
            + "}}");

    // 결과 코드(3000 처리 중)와 상관없이 ID만 돌려준다. 결과는 그 ID로 지금의 결과 조회가 묻는다
    assertThat(find(gateway(true))).isEqualTo("M-ours");

    List<MockSolapi.Received> calls = solapi.received();
    assertThat(calls).hasSize(2);
    String first = URLDecoder.decode(calls.get(0).query(), StandardCharsets.UTF_8);
    assertThat(first)
        .contains("limit=500")
        .contains("dateType=CREATED")
        .contains("startDate=2026-11-30T06:00:00Z")
        .contains("endDate=2026-11-30T12:10:00Z")
        .doesNotContain("startKey")
        .doesNotContain("criteria")
        .doesNotContain("customFields");
    assertThat(URLDecoder.decode(calls.get(1).query(), StandardCharsets.UTF_8))
        .contains("startKey=K2");
    assertThat(counted("found")).isEqualTo(1);
  }

  @Test
  void 없거나_여럿이면_찾지_않은_것이다() {
    solapi.reply(SolapiClient.LIST_PATH, 200, page(null));
    assertThat(find(gateway(true))).isNull();

    // 같은 묶음 ID로 두 번 나간 문자(서로 다른 실제 발송)는 어느 쪽인지 몰라 쓰지 않는다
    solapi.reply(
        SolapiClient.LIST_PATH,
        200,
        page(
            null,
            message("M1", "4000", batch.toString()),
            message("M2", "3040", batch.toString())));
    assertThat(find(gateway(true))).isNull();
    assertThat(counted("none")).isEqualTo(1);
    assertThat(counted("multiple")).isEqualTo(1);
  }

  @Test
  void 같은_메시지가_두_쪽에_나와도_한_통이다() {
    solapi.reply(SolapiClient.LIST_PATH, 200, page("K", message("M1", "4000", batch.toString())));
    solapi.reply(SolapiClient.LIST_PATH, 200, page(null, message("M1", "4000", batch.toString())));

    assertThat(find(gateway(true))).isEqualTo("M1");
  }

  @Test
  void 조회가_실패하거나_쪽_예산_안에_끝나지_않으면_일부만_보고_판단하지_않는다() {
    solapi.reply(SolapiClient.LIST_PATH, 500, "{\"errorCode\":\"InternalError\"}");
    assertThat(find(gateway(true))).isNull();

    solapi.reset();
    // 끝나지 않는 목록: 첫 쪽에 우리 문자가 있어도 다 보지 못했으면 쓰지 않는다(뒤에 같은 묶음이 더 있을 수 있음)
    solapi.reply(SolapiClient.LIST_PATH, 200, page("K", message("M1", "4000", batch.toString())));
    for (int i = 1; i < SolapiSmsGateway.LOOKUP_PAGES_PER_CALL + 2; i++) {
      solapi.reply(SolapiClient.LIST_PATH, 200, page("K" + i));
    }
    assertThat(find(gateway(true))).isNull();
    assertThat(solapi.received()).hasSize(SolapiSmsGateway.LOOKUP_PAGES_PER_MESSAGE);
  }

  @Test
  void 앞_문자의_목록이_끝나지_않아도_그_문자만_건너뛰고_남은_쪽으로_뒤_문자를_찾는다() {
    UUID later = UUID.randomUUID();
    // 앞 문자: 문자당 쪽 수 안에 끝나지 않음
    for (int i = 0; i < SolapiSmsGateway.LOOKUP_PAGES_PER_MESSAGE; i++) {
      solapi.reply(SolapiClient.LIST_PATH, 200, page("K" + i));
    }
    solapi.reply(
        SolapiClient.LIST_PATH, 200, page(null, message("M-later", "4000", later.toString())));

    Map<UUID, String> found =
        gateway(true)
            .findMessageIds(
                List.of(
                    new DeliveryQuery(batch, null, SENT_AT),
                    new DeliveryQuery(later, null, SENT_AT)));

    assertThat(found).containsExactly(Map.entry(later, "M-later"));
    assertThat(solapi.received()).hasSize(SolapiSmsGateway.LOOKUP_PAGES_PER_MESSAGE + 1);
    // 매 주기 같은 문자를 다 보지 못하는지 운영에서 본다(묶음 ID·번호 없이 결과별 수만)
    assertThat(counted("incomplete")).isEqualTo(1);
    assertThat(counted("found")).isEqualTo(1);
  }

  @Test
  void 한_번의_찾기는_여러_문자를_합쳐_정한_쪽_수까지만_부른다() {
    List<DeliveryQuery> queries = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      queries.add(new DeliveryQuery(UUID.randomUUID(), null, SENT_AT));
      solapi.reply(SolapiClient.LIST_PATH, 200, page(null));
    }

    Map<UUID, String> found = gateway(true).findMessageIds(queries);

    assertThat(found).isEmpty();
    assertThat(solapi.received()).hasSize(SolapiSmsGateway.LOOKUP_PAGES_PER_CALL);
    // 지표는 문자 단위: 찾아 본 5통은 없음, 예산이 없어 시도하지 못한 3통은 다음 주기로 밀림
    assertThat(counted("none")).isEqualTo(SolapiSmsGateway.LOOKUP_PAGES_PER_CALL);
    assertThat(counted("skipped")).isEqualTo(8 - SolapiSmsGateway.LOOKUP_PAGES_PER_CALL);
  }

  @Test
  void 한_문자의_찾기가_실패하면_이번_찾기를_멈춰_장애_때_호출을_늘리지_않는다() {
    solapi.reply(SolapiClient.LIST_PATH, 500, "{\"errorCode\":\"InternalError\"}");
    List<DeliveryQuery> queries =
        List.of(
            new DeliveryQuery(UUID.randomUUID(), null, SENT_AT),
            new DeliveryQuery(UUID.randomUUID(), null, SENT_AT),
            new DeliveryQuery(UUID.randomUUID(), null, SENT_AT));

    assertThat(gateway(true).findMessageIds(queries)).isEmpty();
    assertThat(solapi.received()).hasSize(1);
    assertThat(counted("failed")).isEqualTo(1);
    assertThat(counted("skipped")).isEqualTo(2);
  }

  @Test
  void 호출_한도면_x_retry_after_동안_찾지_않고_결과_조회는_막지_않는다() {
    SolapiSmsGateway gateway = gateway(true);
    solapi.header("x-retry-after", "4.554");
    solapi.reply(
        SolapiClient.LIST_PATH,
        429,
        "{\"errorCode\":\"TooManyRequests\",\"message\":\"잦은 호출로 제한되었습니다.\"}");
    assertThat(find(gateway)).isNull();
    assertThat(solapi.received()).hasSize(1);

    // 쉬는 동안(최소 5초): 업체를 부르지 않는다
    clock.advance(Duration.ofSeconds(4));
    assertThat(find(gateway)).isNull();
    assertThat(solapi.received()).hasSize(1);
    assertThat(counted("rate_limited")).isEqualTo(1);
    assertThat(counted("paused")).isEqualTo(1);

    // 쉬는 동안에도 메시지 ID가 있는 문자의 결과 조회는 그대로 묻는다
    solapi.listed("M9", "4000", batch.toString());
    assertThat(gateway.queryResults(List.of(new DeliveryQuery(batch, "M9", SENT_AT))).get(batch))
        .isEqualTo(DeliveryOutcome.DELIVERED);
    assertThat(solapi.received()).hasSize(2);

    // 쉬기가 끝나면 다시 찾는다
    clock.advance(Duration.ofSeconds(2));
    solapi.reply(SolapiClient.LIST_PATH, 200, page(null, message("M1", "4000", batch.toString())));
    assertThat(find(gateway)).isEqualTo("M1");
  }

  @Test
  void 결과_조회가_호출_한도면_예외는_그대로이고_찾기도_쉰다() {
    SolapiSmsGateway gateway = gateway(true);
    solapi.reply(SolapiClient.LIST_PATH, 429, "{\"errorCode\":\"TooManyRequests\"}");

    assertThatThrownBy(() -> gateway.queryResults(List.of(new DeliveryQuery(batch, "M9", SENT_AT))))
        .isInstanceOf(IllegalStateException.class);

    assertThat(find(gateway)).isNull();
    assertThat(solapi.received()).hasSize(1);
  }

  @Test
  void 보낸_시각을_모르거나_이미_ID가_있으면_찾지_않는다() {
    SolapiSmsGateway gateway = gateway(true);

    assertThat(
            gateway.findMessageIds(
                List.of(new DeliveryQuery(batch, null), new DeliveryQuery(batch, "M1", SENT_AT))))
        .isEmpty();
    assertThat(solapi.received()).isEmpty();
  }

  @Test
  void 결과_조회는_메시지_ID로만_묻고_ID가_없는_문자는_범위로_찾지_않고_결과_없음이다() {
    solapi.listed("M1", "4000", batch.toString());
    UUID other = UUID.randomUUID();

    var results =
        gateway(true)
            .queryResults(
                List.of(
                    new DeliveryQuery(batch, "M1", SENT_AT),
                    new DeliveryQuery(other, null, SENT_AT)));

    assertThat(results.get(batch)).isEqualTo(DeliveryOutcome.DELIVERED);
    assertThat(results.get(other)).isEqualTo(DeliveryOutcome.NONE);
    assertThat(solapi.received()).hasSize(1);
    assertThat(URLDecoder.decode(solapi.received().getFirst().query(), StandardCharsets.UTF_8))
        .contains("messageIds")
        .doesNotContain("startDate");
  }

  @Test
  void 날짜는_초까지_고정_형식이고_시작은_내림_끝은_올림이다() {
    Instant fractional = Instant.parse("2026-11-30T12:00:00.123456Z");
    solapi.reply(SolapiClient.LIST_PATH, 200, page(null));

    gateway(true).findMessageIds(List.of(new DeliveryQuery(batch, null, fractional)));

    String query = URLDecoder.decode(solapi.received().getFirst().query(), StandardCharsets.UTF_8);
    assertThat(query)
        .contains("startDate=2026-11-30T06:00:00Z&")
        .contains("endDate=2026-11-30T12:10:01Z");
  }

  /** 테스트가 시각을 옮기는 시계. */
  private static final class MovableClock extends Clock {
    private Instant now;

    MovableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration by) {
      now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
