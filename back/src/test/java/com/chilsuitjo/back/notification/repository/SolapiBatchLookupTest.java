package com.chilsuitjo.back.notification.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.dto.DeliveryQuery;
import com.chilsuitjo.back.notification.rule.DeliveryOutcome;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 메시지 ID 없이 보낸 문자(결과 모름)를 묶음 ID로 찾기(OPS-1)를 가짜 솔라피 서버로 본다. 실제 업체를 부르지 않는다. 날짜 범위 쿼리 이름은 실제 업체로 확인하지
 * 않았고 기본 꺼짐이다.
 */
class SolapiBatchLookupTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
  private static final Instant SENT_AT = Instant.parse("2026-11-30T12:00:00Z");

  private final MockSolapi solapi = new MockSolapi();
  private final UUID batch = UUID.randomUUID();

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
    return new SolapiSmsGateway(new SolapiClient(settings, CLOCK), enabled, Duration.ofHours(6));
  }

  private DeliveryOutcome ask(SolapiSmsGateway gateway) {
    return gateway.queryResults(List.of(new DeliveryQuery(batch, null, SENT_AT))).get(batch);
  }

  private static String page(String nextKey, String... entries) {
    return "{\"limit\":500,\"messageList\":{"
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
        + "\",\"customFields\":{\"batchLeadId\":\""
        + batchLeadId
        + "\"}}";
  }

  @Test
  void 꺼져_있으면_업체를_부르지_않고_지금처럼_결과_없음이다() {
    assertThat(ask(gateway(false))).isEqualTo(DeliveryOutcome.NONE);
    assertThat(solapi.received()).isEmpty();
  }

  @Test
  void 보낸_시각_앞뒤의_좁은_범위를_쪽마다_따라가_묶음_ID가_똑같은_한_통의_결과를_쓴다() {
    String other = UUID.randomUUID().toString();
    solapi.reply(
        SolapiClient.LIST_PATH,
        200,
        page("K2", message("M-other", "4000", other), message("M-near", "4000", batch + "x")));
    solapi.reply(
        SolapiClient.LIST_PATH, 200, page(null, message("M-ours", "4000", batch.toString())));

    assertThat(ask(gateway(true))).isEqualTo(DeliveryOutcome.DELIVERED);

    List<MockSolapi.Received> calls = solapi.received();
    assertThat(calls).hasSize(2);
    String first = URLDecoder.decode(calls.get(0).query(), StandardCharsets.UTF_8);
    assertThat(first)
        .contains("startDate=2026-11-30T06:00:00Z")
        .contains("endDate=2026-11-30T12:10:00Z")
        .doesNotContain("startKey");
    assertThat(URLDecoder.decode(calls.get(1).query(), StandardCharsets.UTF_8))
        .contains("startKey=K2");
  }

  @Test
  void 찾은_한_통이_실패_코드면_실패다() {
    solapi.reply(SolapiClient.LIST_PATH, 200, page(null, message("M1", "3040", batch.toString())));

    assertThat(ask(gateway(true))).isEqualTo(DeliveryOutcome.FAILED);
  }

  @Test
  void 없거나_여럿이면_결과_없음이다() {
    solapi.reply(SolapiClient.LIST_PATH, 200, page(null));
    assertThat(ask(gateway(true))).isEqualTo(DeliveryOutcome.NONE);

    solapi.reply(
        SolapiClient.LIST_PATH,
        200,
        page(
            null,
            message("M1", "4000", batch.toString()),
            message("M2", "4000", batch.toString())));
    assertThat(ask(gateway(true))).isEqualTo(DeliveryOutcome.NONE);
  }

  @Test
  void 조회가_실패하거나_쪽이_끝나지_않으면_일부만_보고_판단하지_않고_결과_없음이다() {
    solapi.reply(SolapiClient.LIST_PATH, 500, "{\"errorCode\":\"InternalError\"}");
    assertThat(ask(gateway(true))).isEqualTo(DeliveryOutcome.NONE);

    solapi.reset();
    // 끝나지 않는 목록: 첫 쪽에 우리 문자가 있어도 다 보지 못했으면 쓰지 않는다(뒤에 같은 묶음이 더 있을 수 있음)
    solapi.reply(SolapiClient.LIST_PATH, 200, page("K", message("M1", "4000", batch.toString())));
    for (int i = 1; i < SolapiClient.MAX_PAGES; i++) {
      solapi.reply(SolapiClient.LIST_PATH, 200, page("K" + i));
    }
    assertThat(ask(gateway(true))).isEqualTo(DeliveryOutcome.NONE);
    assertThat(solapi.received()).hasSize(SolapiClient.MAX_PAGES);
  }

  @Test
  void 보낸_시각을_모르면_찾지_않는다() {
    DeliveryOutcome outcome =
        gateway(true).queryResults(List.of(new DeliveryQuery(batch, null))).get(batch);

    assertThat(outcome).isEqualTo(DeliveryOutcome.NONE);
    assertThat(solapi.received()).isEmpty();
  }

  @Test
  void 같은_메시지가_두_쪽에_나와도_한_통이다() {
    solapi.reply(SolapiClient.LIST_PATH, 200, page("K", message("M1", "4000", batch.toString())));
    solapi.reply(SolapiClient.LIST_PATH, 200, page(null, message("M1", "4000", batch.toString())));

    assertThat(ask(gateway(true))).isEqualTo(DeliveryOutcome.DELIVERED);
  }

  @Test
  void 날짜는_초까지_고정_형식이고_시작은_내림_끝은_올림이다() {
    Instant fractional = Instant.parse("2026-11-30T12:00:00.123456Z");
    solapi.reply(SolapiClient.LIST_PATH, 200, page(null));

    gateway(true).queryResults(List.of(new DeliveryQuery(batch, null, fractional)));

    String query = URLDecoder.decode(solapi.received().getFirst().query(), StandardCharsets.UTF_8);
    assertThat(query)
        .contains("startDate=2026-11-30T06:00:00Z&")
        .contains("endDate=2026-11-30T12:10:01Z");
  }

  @Test
  void 한_번의_조회에서는_세_통까지만_찾고_나머지는_결과_없음이다() {
    List<DeliveryQuery> queries = new java.util.ArrayList<>();
    for (int i = 0; i < 5; i++) {
      queries.add(new DeliveryQuery(UUID.randomUUID(), null, SENT_AT));
      solapi.reply(SolapiClient.LIST_PATH, 200, page(null));
    }

    var results = gateway(true).queryResults(queries);

    assertThat(results)
        .hasSize(5)
        .allSatisfy((k, v) -> assertThat(v).isEqualTo(DeliveryOutcome.NONE));
    assertThat(solapi.received()).hasSize(SolapiSmsGateway.LOOKUPS_PER_QUERY);
  }

  @Test
  void 메시지_ID가_있는_문자는_지금처럼_ID로만_묻고_범위로_찾지_않는다() {
    solapi.listed("M1", "4000", batch.toString());

    DeliveryOutcome outcome =
        gateway(true).queryResults(List.of(new DeliveryQuery(batch, "M1", SENT_AT))).get(batch);

    assertThat(outcome).isEqualTo(DeliveryOutcome.DELIVERED);
    assertThat(solapi.received()).hasSize(1);
    assertThat(URLDecoder.decode(solapi.received().getFirst().query(), StandardCharsets.UTF_8))
        .contains("messageIds")
        .doesNotContain("startDate");
  }
}
