package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.notification.repository.MockSolapi;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * 묶음 ID 찾기 조회 진단(#686, 인프라·B 합의). 시험 DB와 가짜 솔라피 서버로만 본다(실제 업체를 부르지 않음). 업체에는 목록 조회만 가고, DB는 바뀌지
 * 않으며, 출력에 메시지 ID·번호가 없는지 본다.
 */
@SpringBootTest(properties = "app.outbox.worker.enabled=false")
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class SmsLookupCheckCommandTest {

  /** 업체 목록 경로({@code SolapiClient.LIST_PATH}, 패키지 밖이라 값으로 둠). */
  private static final String LIST_PATH = "/messages/v4/list";

  private static final Instant SENT_AT = Instant.parse("2026-11-30T12:00:00Z");

  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbc;

  private final MockSolapi solapi = new MockSolapi();
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();
  private UUID room;
  private UUID party;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999996', '테스트', '진단동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999996', '진단 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    party = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party (id, room_record_id, side, status, created_at, version)
        VALUES (?, ?, 'LANDLORD', 'INVITED', CURRENT_TIMESTAMP, 0)
        """,
        party,
        room);
  }

  @AfterEach
  void close() {
    solapi.close();
  }

  // ---- 업체 목록 결과 ----

  @Test
  void 저장된_메시지_ID가_찾은_것_안에_있으면_0이고_조회기와_같은_범위로_목록만_묻는다() {
    UUID lead = notice("SENT", "M-ours", null);

    solapi.reply(LIST_PATH, 200, page(message("M-ours", "4000", lead)));

    assertThat(run(lead)).isZero();
    assertThat(out())
        .isEqualTo(
            "lead=self found=1 statuses=4000:1 stored_id=present match=yes incomplete=false");
    assertThat(out()).doesNotContain("M-ours");
    List<MockSolapi.Received> calls = solapi.received();
    assertThat(calls).hasSize(1);
    assertThat(calls.getFirst().method()).isEqualTo("GET");
    assertThat(calls.getFirst().path()).isEqualTo(LIST_PATH);
    // 조회기와 같은 범위: 보낸 시각 앞 lookback(기본 1일)부터 뒤 10분까지
    assertThat(URLDecoder.decode(calls.getFirst().query(), StandardCharsets.UTF_8))
        .contains("startDate=2026-11-29T12:00:00Z")
        .contains("endDate=2026-11-30T12:10:00Z");
  }

  @Test
  void 묶음의_한_통을_넣으면_이끈_통지로_묻고_저장된_ID가_없으면_찾은_것만_알린다() {
    UUID lead = notice("SENT", null, null);
    UUID member = notice("SENT", null, lead);

    solapi.reply(LIST_PATH, 200, page(message("M-ours", "3000", lead)));

    assertThat(run(member)).isZero();
    assertThat(out())
        .isEqualTo(
            "lead=other found=1 statuses=3000:1 stored_id=absent match=n/a incomplete=false");
    assertThat(URLDecoder.decode(solapi.received().getFirst().query(), StandardCharsets.UTF_8))
        .doesNotContain(member.toString());
  }

  @Test
  void 찾았지만_저장된_ID가_없으면_3이다() {
    UUID lead = notice("DELIVERED", "M-stored", null);

    solapi.reply(LIST_PATH, 200, page(message("M-a", "4000", lead), message("M-b", "3059", lead)));

    assertThat(run(lead)).isEqualTo(3);
    assertThat(out())
        .isEqualTo(
            "lead=self found=2 statuses=3059:1,4000:1 stored_id=present match=no"
                + " incomplete=false");
  }

  @Test
  void 같은_묶음_ID가_여러_통이면_저장된_ID가_그_안에_있어도_조회기가_쓰지_않으므로_3이다() {
    UUID stored = notice("SENT", "M-a", null);
    UUID absent = notice("SENT", null, null);

    solapi.reply(
        LIST_PATH, 200, page(message("M-a", "4000", stored), message("M-b", "4000", stored)));
    assertThat(run(stored)).isEqualTo(3);
    assertThat(out()).contains("found=2").contains("match=yes");

    solapi.reply(
        LIST_PATH, 200, page(message("M-c", "4000", absent), message("M-d", "4000", absent)));
    assertThat(run(absent)).isEqualTo(3);
    assertThat(out()).contains("found=2").contains("stored_id=absent").contains("match=n/a");
  }

  @Test
  void 출력과_오류에_메시지_ID_키_번호가_없다() {
    UUID lead = notice("SENT", "M-secret-id", null);

    solapi.reply(LIST_PATH, 500, "{\"errorCode\":\"M-secret-id test-key 0212345678\"}");
    assertThat(run(lead)).isEqualTo(5);
    String all = out() + err.toString(StandardCharsets.UTF_8);
    assertThat(all)
        .doesNotContain("M-secret-id")
        .doesNotContain("test-key")
        .doesNotContain("test-secret")
        .doesNotContain("0212345678");
  }

  @Test
  void 찾는_범위는_lookback_설정을_따른다() {
    UUID lead = notice("SENT", "M-ours", null);

    solapi.reply(LIST_PATH, 200, page(message("M-ours", "4000", lead)));
    assertThat(run(lead, "--app.sms.solapi.batch-lookup.lookback=6h")).isZero();

    assertThat(URLDecoder.decode(solapi.received().getFirst().query(), StandardCharsets.UTF_8))
        .contains("startDate=2026-11-30T06:00:00Z");
  }

  @Test
  void 다_보았지만_다른_묶음뿐이면_못_찾아_4다() {
    UUID lead = notice("FAILED", "M-stored", null);

    solapi.reply(LIST_PATH, 200, page(message("M-other", "4000", UUID.randomUUID())));

    assertThat(run(lead)).isEqualTo(4);
    assertThat(out()).startsWith("lead=self found=0 ").contains("incomplete=false");
  }

  @Test
  void 정한_쪽_수_안에_다_보지_못하면_5다() {
    UUID lead = notice("SENT", "M-stored", null);

    solapi.reply(LIST_PATH, 200, paged("K2", message("M-x", "4000", UUID.randomUUID())));
    solapi.reply(LIST_PATH, 200, paged("K3", message("M-y", "4000", UUID.randomUUID())));

    assertThat(run(lead)).isEqualTo(5);
    assertThat(out()).contains("incomplete=true");
    assertThat(solapi.received()).hasSize(2); // 문자 하나의 쪽 수(조회기와 같음)까지만
  }

  @Test
  void 호출_한도에_걸리면_다시_묻지_않고_5다() {
    UUID lead = notice("SENT", "M-stored", null);

    solapi.reply(LIST_PATH, 429, "{\"errorCode\":\"TooManyRequests\"}");

    assertThat(run(lead)).isEqualTo(5);
    assertThat(solapi.received()).hasSize(1);
  }

  @Test
  void 업체_오류면_5다() {
    UUID lead = notice("SENT", "M-stored", null);

    solapi.reply(LIST_PATH, 500, "{\"errorCode\":\"InternalError\"}");

    assertThat(run(lead)).isEqualTo(5);
  }

  // ---- 대상 아님·설정 ----

  @Test
  void 보내지_않았거나_취소됐거나_묶음_ID가_없거나_서비스_안_알림이면_업체를_부르지_않고_2다() {
    UUID requested = insert("REQUESTED", "SMS", null, null, null);
    UUID cancelled = insert("CANCELLED", "SMS", null, null, null);
    UUID noBatch = insert("SENT", "SMS", Timestamp.from(SENT_AT), null, null);
    UUID inApp = insert("VIEWED", "IN_APP", null, null, null);

    for (UUID id : List.of(requested, cancelled, noBatch, inApp, UUID.randomUUID())) {
      assertThat(run(id)).as(id.toString()).isEqualTo(2);
    }
    assertThat(solapi.received()).isEmpty();
  }

  @Test
  void solapi_방식이_아니거나_설정이_비면_업체를_부르지_않고_2다() {
    UUID lead = notice("SENT", "M-ours", null);

    assertThat(run(lead, "--app.sms.mode=fake")).isEqualTo(2);
    assertThat(run(lead, "--app.sms.solapi.api-key=")).isEqualTo(2);
    assertThat(solapi.received()).isEmpty();
  }

  @Test
  void 인자는_명령_하나만_받는다() {
    UUID lead = notice("SENT", "M-ours", null);
    PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
    PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8);

    assertThat(
            SmsLookupCheckCommand.run(
                new String[] {
                  SmsLookupCheckCommand.CHECK + "=" + lead, "--spring.datasource.url=x"
                },
                o,
                e))
        .isEqualTo(2);
    assertThat(SmsLookupCheckCommand.run(new String[] {"--sms-lookup-chek=" + lead}, o, e))
        .isEqualTo(2);
    assertThat(
            SmsLookupCheckCommand.run(new String[] {SmsLookupCheckCommand.CHECK + "=nope"}, o, e))
        .isEqualTo(2);
    assertThat(solapi.received()).isEmpty();
  }

  @Test
  void DB를_바꾸지_않는다() {
    UUID lead = notice("SENT", "M-ours", null);
    String before = snapshot(lead);
    long outbox = jdbc.queryForObject("SELECT count(*) FROM state.outbox", Long.class);

    solapi.reply(LIST_PATH, 200, page(message("M-ours", "4000", lead)));
    assertThat(run(lead)).isZero();

    assertThat(snapshot(lead)).isEqualTo(before);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM state.outbox", Long.class))
        .isEqualTo(outbox);
  }

  // ---- 도우미 ----

  private int run(UUID noticeId, String... overrides) {
    out.reset();
    err.reset();
    HikariDataSource db;
    try {
      db = dataSource.unwrap(HikariDataSource.class);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
    List<String> extra =
        new ArrayList<>(
            List.of(
                "--spring.datasource.url=" + db.getJdbcUrl(),
                "--spring.datasource.username=" + db.getUsername(),
                "--spring.datasource.password=" + db.getPassword(),
                "--app.sms.mode=solapi",
                "--app.sms.solapi.base-url=" + solapi.baseUrl(),
                "--app.sms.solapi.api-key=test-key",
                "--app.sms.solapi.api-secret=test-secret",
                "--app.sms.solapi.sender=0212345678"));
    // 같은 설정을 두 번 넘기면 Spring이 값을 이어 붙이므로, 덮을 설정은 기본 값을 빼고 넣는다
    for (String override : overrides) {
      String key = override.substring(0, override.indexOf('=') + 1);
      extra.removeIf(arg -> arg.startsWith(key));
      extra.add(override);
    }
    return SmsLookupCheckCommand.compute(
        new String[] {SmsLookupCheckCommand.CHECK + "=" + noticeId},
        extra.toArray(String[]::new),
        new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
  }

  private String out() {
    return out.toString(StandardCharsets.UTF_8).strip();
  }

  /** 보낸 문자 통지. {@code lead}가 없으면 스스로 이끈 통지다. */
  private UUID notice(String status, String messageId, UUID lead) {
    return insert(status, "SMS", Timestamp.from(SENT_AT), messageId, lead == null ? SELF : lead);
  }

  private static final UUID SELF = new UUID(0, 0);

  private UUID insert(
      String status, String channel, Timestamp sentAt, String messageId, UUID batchLead) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.notice
          (id, room_record_id, recipient_party_id, kind, channel, status, sent_at,
           provider_message_id, batch_lead_id, cancelled_at, created_at, version)
        VALUES (?, ?, ?, 'INFO', ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        party,
        channel,
        status,
        sentAt,
        messageId,
        SELF.equals(batchLead) ? id : batchLead,
        "CANCELLED".equals(status) ? Timestamp.from(SENT_AT) : null);
    return id;
  }

  private String snapshot(UUID id) {
    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM state.notice WHERE id = ?", id);
    return row.toString();
  }

  private static String page(String... entries) {
    return paged(null, entries);
  }

  private static String paged(String nextKey, String... entries) {
    return "{\"startKey\":null,\"limit\":500,\"messageList\":{"
        + String.join(",", entries)
        + "}"
        + (nextKey == null ? "" : ",\"nextKey\":\"" + nextKey + "\"")
        + "}";
  }

  private static String message(String id, String status, UUID batchLeadId) {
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
}
