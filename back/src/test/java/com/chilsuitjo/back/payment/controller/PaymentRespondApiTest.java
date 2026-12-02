package com.chilsuitjo.back.payment.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.service.FakeWaitService;
import com.chilsuitjo.back.payment.rule.PaymentAmountConfirmed;
import com.chilsuitjo.back.payment.service.PaymentService;
import com.chilsuitjo.back.payment.service.RepairPhotoScope;
import com.chilsuitjo.back.photo.dto.PhotoTarget;
import com.chilsuitjo.back.photo.rule.PhotoTargetType;
import com.jayway.jsonpath.JsonPath;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 06 MONEY-2 금액 응답({@code POST /api/payments/{id}/respond})을 보안·pipeline·진짜 저장(PostgreSQL)까지 띄워 본다.
 * 지불은 SQL로 넣지 않고 지불 기록 API로 만든다.
 *
 * <p>기대값: 06 4-0(응답은 200 + {@code AnswerResult}, 같은 키면 지금 상태 + {@code Idempotent-Replayed}), 03
 * F(맞아요면 같이 확인한 판이 정해지고 기준 금액에 들어감), MONEY-2a(이견은 원래 기록 옆에 남고 기준 금액에 들어가지 않음), {@code
 * AnswerSupport} 순서, {@code PaymentAmountConfirmed}(맞아요일 때만, 저장한 뒤 같은 트랜잭션).
 *
 * <p>응답 요청은 가짜({@code FakeWaitService})라 상태만 확인한다. pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로
 * 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@RecordApplicationEvents
class PaymentRespondApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FakeWaitService waits;
  @Autowired private PaymentService payments;
  @Autowired private RepairPhotoScope repairPhotos;
  @Autowired private ApplicationEvents events;
  @Autowired private PlatformTransactionManager transactionManager;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID repair;
  private UUID payment;

  @BeforeEach
  void setUp() throws Exception {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = insertRoom();
    tenant = member();
    landlord = member();
    seat(PartySide.TENANT, tenant);
    seat(PartySide.LANDLORD, landlord);
    repair = insertRepair();
    String created =
        mvc.perform(
                post("/api/repair-cases/{id}/payments", repair)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "m1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"payer\":{\"kind\":\"TENANT\"},\"payee\":{\"kind\":\"VENDOR\"},"
                            + "\"amount\":82000,\"paidOn\":\"2026-11-27\"}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    payment = UUID.fromString(JsonPath.read(created, "$.id"));
  }

  @Test
  void 상대가_맞아요하면_같이_확인한_판이_정해지고_기준_금액에_들어간다() throws Exception {
    respond(landlord, "r1", "{\"answer\":\"ACK\",\"seenVersionNo\":1}")
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist(PaymentController.REPLAYED))
        .andExpect(jsonPath("$.targetId").value(payment.toString()))
        .andExpect(jsonPath("$.versionNo").value(1))
        .andExpect(jsonPath("$.state").value("ACK"));

    Map<String, Object> row = paymentRow();
    assertThat(row).containsEntry("response", "ACK").containsEntry("confirm_strength", "BOTH");
    assertThat(row.get("confirmed_version_id")).isEqualTo(row.get("current_version_id"));
    assertThat(waits.statusOf(amountRequest(), RequestKind.AMOUNT_CONFIRM))
        .contains(RequestStatus.ANSWERED);
    assertThat(events.stream(PaymentAmountConfirmed.class))
        .containsExactly(new PaymentAmountConfirmed(room, repair, payment));
    assertThat(payments.confirmedTotal(room, repair)).isEqualTo(82_000);
  }

  @Test
  void 이견은_원래_기록_옆에_남고_기준_금액에_들어가지_않는다() throws Exception {
    respond(landlord, "r1", "{\"answer\":\"DISPUTE\",\"reason\":\"8만 원이었어요\",\"seenVersionNo\":1}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("DISPUTE"));

    Map<String, Object> row = paymentRow();
    assertThat(row)
        .containsEntry("response", "DISPUTE")
        .containsEntry("confirm_strength", "ONE_SIDE");
    assertThat(row.get("confirmed_version_id")).isEqualTo(row.get("current_version_id"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.payment_version WHERE payment_id = ?",
                Long.class,
                payment))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT reason FROM record.action WHERE payment_id = ? AND type = 'RESPOND_AMOUNT'",
                String.class,
                payment))
        .isEqualTo("8만 원이었어요");
    assertThat(waits.statusOf(amountRequest(), RequestKind.AMOUNT_CONFIRM))
        .contains(RequestStatus.ANSWERED);
    assertThat(events.stream(PaymentAmountConfirmed.class)).isEmpty();
    assertThat(payments.confirmedTotal(room, repair)).isZero();
  }

  @Test
  void 보류된_지불을_보충하면_본_판을_유지하고_다시_금액을_확인한다() throws Exception {
    String evidence =
        "{\"description\":\"영수증 내용을 덧붙였어요\",\"uploadTickets\":[\"" + UUID.randomUUID() + "\"]}";
    supplement(tenant, "s-before", evidence)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    holdAmount();
    Object seenVersion = paymentRow().get("confirmed_version_id");
    supplement(landlord, "s-other", evidence)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_COUNTERPART_SIDE"));
    supplement(tenant, "s-empty", "{}")
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("EVIDENCE_REQUIRED"));
    supplement(tenant, "s1", evidence)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("PENDING"));
    supplement(tenant, "s1", evidence)
        .andExpect(status().isOk())
        .andExpect(header().string(PaymentController.REPLAYED, "true"));
    assertThat(paymentRow())
        .containsEntry("confirmed_version_id", seenVersion)
        .containsEntry("response", "PENDING");
    assertThat(waits.statusOf(amountRequest(), RequestKind.AMOUNT_CONFIRM))
        .contains(RequestStatus.WAITING);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM record.action WHERE payment_id = ? AND type = 'SUPPLEMENT_PAYMENT'",
                Long.class,
                payment))
        .isEqualTo(1);
    detail(tenant)
        .andExpect(jsonPath("$.money.pendingTotal").value(82000))
        .andExpect(jsonPath("$.money.payments[0].response").value("PENDING"))
        .andExpect(jsonPath("$.money.payments[0].photos[0].stage").value("EVIDENCE"));
    respond(landlord, "r2", "{\"answer\":\"ACK\",\"seenVersionNo\":1}").andExpect(status().isOk());
    assertThat(payments.confirmedTotal(room, repair)).isEqualTo(82_000);
  }

  @Test
  void 보충_뒤_고친_내용_재요청은_같은_7일_한도로_막힌다() throws Exception {
    holdAmount();
    UUID correction = requestAmountCorrection();
    rejectCorrection(correction);
    String evidence = "{\"description\":\"영수증 내용을 덧붙였어요\"}";
    supplement(tenant, "s1", evidence).andExpect(status().isOk());
    postJson(tenant, "retry-first", "/api/corrections/" + correction + "/resubmit", evidence)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ASKED_RECENTLY"));
  }

  @Test
  void 고친_내용_재요청_뒤_보충도_같은_7일_한도로_막힌다() throws Exception {
    holdAmount();
    UUID correction = requestAmountCorrection();
    rejectCorrection(correction);
    String evidence =
        "{\"description\":\"영수증 내용을 덧붙였어요\",\"uploadTickets\":[\"" + UUID.randomUUID() + "\"]}";
    String body =
        postJson(tenant, "retry-first", "/api/corrections/" + correction + "/resubmit", evidence)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    UUID retry = UUID.fromString(JsonPath.read(body, "$.correctionId"));
    detail(tenant)
        .andExpect(
            jsonPath("$.money.payments[0].corrections[1].photos[0].stage").value("EVIDENCE"));
    assertThat(repairPhotos.quota(room, repair).countedTargets())
        .contains(new PhotoTarget.Ref(PhotoTargetType.CORRECTION_REQUEST, retry));
    supplement(tenant, "s1", evidence)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ASKED_RECENTLY"));
  }

  @Test
  void 응답_전에는_바로_고치고_보류_뒤_고친_판은_별도_금액_확인이_필요하다() throws Exception {
    String changeDate = "{\"field\":\"paidOn\",\"newValue\":\"2026-11-28\"}";
    correct("c-before", changeDate)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result").value("APPLIED"));
    detail(tenant)
        .andExpect(jsonPath("$.money.payments[0].paidOn").value("2026-11-28"))
        .andExpect(jsonPath("$.money.payments[0].versionNo").value(2));
    respond(
            landlord,
            "r1",
            "{\"answer\":\"NEED_MORE\",\"reason\":\"영수증이 필요해요\",\"seenVersionNo\":2}")
        .andExpect(status().isOk());
    correct("c-before", changeDate)
        .andExpect(status().isOk())
        .andExpect(header().string(PaymentController.REPLAYED, "true"))
        .andExpect(jsonPath("$.result").value("APPLIED"));
    UUID correction = requestAmountCorrection();
    detail(landlord)
        .andExpect(jsonPath("$.money.payments[0].amount").value(82000))
        .andExpect(jsonPath("$.money.payments[0].corrections[0].status").value("WAITING"));
    postJson(
            landlord,
            "ack-correction",
            "/api/corrections/" + correction + "/respond",
            "{\"answer\":\"ACK\",\"seenVersionNo\":2}")
        .andExpect(status().isOk());
    detail(tenant)
        .andExpect(jsonPath("$.money.payments[0].amount").value(92000))
        .andExpect(jsonPath("$.money.payments[0].response").value("PENDING"))
        .andExpect(jsonPath("$.money.pendingTotal").value(92000))
        .andExpect(jsonPath("$.money.confirmedTotal").value(0));
    assertThat(events.stream(PaymentAmountConfirmed.class)).isEmpty();
    assertThat(waits.statusOf(amountRequest(), RequestKind.AMOUNT_CONFIRM))
        .contains(RequestStatus.WAITING);
    respond(landlord, "r2", "{\"answer\":\"ACK\",\"seenVersionNo\":3}").andExpect(status().isOk());
    assertThat(payments.confirmedTotal(room, repair)).isEqualTo(92_000);
  }

  @Test
  void 마이그레이션은_기존_보류가_본_판을_채우고_확인_합계에_넣지_않는다() throws Exception {
    holdAmount();
    jdbc.update("UPDATE state.payment SET confirmed_version_id = NULL WHERE id = ?", payment);

    jdbc.execute(
        (ConnectionCallback<Void>)
            connection -> {
              ScriptUtils.executeSqlScript(
                  connection,
                  new ClassPathResource("db/migration/V34__stamp_observed_payment_versions.sql"));
              return null;
            });

    Map<String, Object> row = paymentRow();
    assertThat(row).containsEntry("confirmed_version_id", row.get("current_version_id"));
    assertThat(payments.confirmedTotal(room, repair)).isZero();
  }

  private void holdAmount() throws Exception {
    respond(
            landlord,
            "r1",
            "{\"answer\":\"NEED_MORE\",\"reason\":\"영수증이 필요해요\",\"seenVersionNo\":1}")
        .andExpect(status().isOk());
  }

  private UUID requestAmountCorrection() throws Exception {
    String body =
        correct("c1", "{\"field\":\"amount\",\"newValue\":92000}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result").value("REQUESTED"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(JsonPath.read(body, "$.correctionIds[0]"));
  }

  private void rejectCorrection(UUID correction) throws Exception {
    postJson(
            landlord,
            "reject-correction",
            "/api/corrections/" + correction + "/respond",
            "{\"answer\":\"NEED_MORE\",\"reason\":\"금액 증빙이 필요해요\",\"seenVersionNo\":1}")
        .andExpect(status().isOk());
  }

  private ResultActions correct(String key, String change) throws Exception {
    return postJson(
        tenant,
        key,
        "/api/corrections",
        "{\"targetKind\":\"PAYMENT\",\"targetId\":\""
            + payment
            + "\",\"reason\":\"지불 정보를 고쳤어요\",\"changes\":["
            + change
            + "]}");
  }

  private ResultActions supplement(UUID member, String key, String body) throws Exception {
    return postJson(member, key, "/api/payments/" + payment + "/supplement", body);
  }

  private ResultActions postJson(UUID member, String key, String path, String body)
      throws Exception {
    return mvc.perform(
        post(path)
            .with(loginAs(member))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions detail(UUID member) throws Exception {
    return mvc.perform(get("/api/repair-cases/{id}", repair).with(loginAs(member)))
        .andExpect(status().isOk());
  }

  @Test
  void 같은_키로_다시_보내면_지금_응답을_같은_모양으로_돌려준다() throws Exception {
    String body = "{\"answer\":\"ACK\",\"seenVersionNo\":1}";
    respond(landlord, "r1", body).andExpect(status().isOk());

    respond(landlord, "r1", body)
        .andExpect(status().isOk())
        .andExpect(header().string(PaymentController.REPLAYED, "true"))
        .andExpect(jsonPath("$.targetId").value(payment.toString()))
        .andExpect(jsonPath("$.versionNo").value(1))
        .andExpect(jsonPath("$.state").value("ACK"));

    assertThat(events.stream(PaymentAmountConfirmed.class)).hasSize(1);
  }

  @Test
  void 기록한_측은_답할_수_없다() throws Exception {
    respond(tenant, "r1", "{\"answer\":\"ACK\",\"seenVersionNo\":1}")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_COUNTERPART_SIDE"));
  }

  @Test
  void 본_판이_지금_판이_아니면_VERSION_CONFLICT() throws Exception {
    respond(landlord, "r1", "{\"answer\":\"ACK\",\"seenVersionNo\":2}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
  }

  @Test
  void 맞아요_뒤에는_다시_답할_수_없다() throws Exception {
    respond(landlord, "r1", "{\"answer\":\"ACK\",\"seenVersionNo\":1}").andExpect(status().isOk());

    respond(landlord, "r2", "{\"answer\":\"DISPUTE\",\"reason\":\"다시 보니 달라요\",\"seenVersionNo\":1}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ACK_FINAL"));
  }

  @Test
  @Tag("invariant-15")
  void 맞아요_뒤에_고치면_상대가_확인할_때까지_확인한_금액이_그대로고_거절하면_계속_그대로다() throws Exception {
    // 양 측이 확인한 사실은 상대 측의 확인 없이 바뀌지 않는다. 고친 내용은 나란히 남는다(03 5장 불변식 15)
    respond(landlord, "r1", "{\"answer\":\"ACK\",\"seenVersionNo\":1}").andExpect(status().isOk());
    assertThat(payments.confirmedTotal(room, repair)).isEqualTo(82_000);

    UUID correction = requestAmountCorrection();

    assertThat(payments.confirmedTotal(room, repair)).isEqualTo(82_000);
    detail(landlord)
        .andExpect(jsonPath("$.money.payments[0].amount").value(82000))
        .andExpect(jsonPath("$.money.payments[0].corrections[0].status").value("WAITING"));

    rejectCorrection(correction);

    assertThat(payments.confirmedTotal(room, repair)).isEqualTo(82_000);
    detail(tenant).andExpect(jsonPath("$.money.payments[0].amount").value(82000));
  }

  @Test
  void 답이_없거나_사유에_주민등록번호_형태가_있으면_거절한다() throws Exception {
    respond(landlord, "r1", "{\"seenVersionNo\":1}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    respond(
            landlord,
            "r2",
            "{\"answer\":\"DISPUTE\",\"reason\":\"900101-1234567\",\"seenVersionNo\":1}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("RESIDENT_ID_BLOCKED"));

    assertThat(paymentRow()).containsEntry("response", "PENDING");
  }

  @Test
  void 없는_지불이거나_당사자가_아니면_404다() throws Exception {
    mvc.perform(
            post("/api/payments/{id}/respond", UUID.randomUUID())
                .with(loginAs(landlord))
                .header("Idempotency-Key", "r1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    respond(member(), "r2", "{\"answer\":\"ACK\",\"seenVersionNo\":1}")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  private ResultActions respond(UUID memberId, String key, String body) throws Exception {
    return mvc.perform(
        post("/api/payments/{id}/respond", payment)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private RequestTarget amountRequest() {
    return RequestTarget.of(TargetKind.PAYMENT, payment);
  }

  private Map<String, Object> paymentRow() {
    return jdbc.queryForMap("SELECT * FROM state.payment WHERE id = ?", payment);
  }

  private UUID insertRoom() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id);
    return id;
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private void seat(PartySide side, UUID memberId) {
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, 'CONNECTED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
        """,
        UUID.randomUUID(),
        room,
        side.name(),
        memberId);
  }

  /** 세입자가 등록한 수리 건(첫 판 포함). 하자 등록 API를 거치지 않고 행만 넣는다. */
  private UUID insertRepair() {
    UUID part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part (id, room_record_id, zone, name, sort_order, created_at, version)
        VALUES (?, ?, '방', '천장', 0, CURRENT_TIMESTAMP, 0)
        """,
        part,
        room);
    UUID id = UUID.randomUUID();
    UUID content = UUID.randomUUID();
    // 머리와 첫 판은 서로를 가리켜(지연 FK) 한 트랜잭션에 넣어야 커밋 때 검사를 지난다
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(tx -> {
          jdbc.update(
              """
              INSERT INTO state.repair_case (id, room_record_id, current_content_id, status,
                defect_ack, money_status, created_by_side, created_at, version)
              VALUES (?, ?, ?, 'NOT_STARTED', 'PENDING', 'UNDECIDED', 'TENANT',
                CURRENT_TIMESTAMP, 0)
              """,
              id,
              room,
              content);
          jdbc.update(
              """
              INSERT INTO record.repair_content (id, room_record_id, repair_case_id, no,
                room_part_id, title, created_by_side, created_at)
              VALUES (?, ?, ?, 1, ?, '천장 누수', 'TENANT', CURRENT_TIMESTAMP)
              """,
              content,
              room,
              id,
              part);
        });
    return id;
  }
}
