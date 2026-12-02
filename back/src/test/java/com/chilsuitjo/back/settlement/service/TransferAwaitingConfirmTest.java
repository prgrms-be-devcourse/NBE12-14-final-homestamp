package com.chilsuitjo.back.settlement.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.action.service.RequestContextTestSupport;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.ConnectionFollowUp;
import com.chilsuitjo.back.notification.service.MoneyAwaitingConfirm;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.room.service.SharingService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연결·다시 공유 때 열 정산 송금의 수령 확인 요청({@link TransferAwaitingConfirm}, #471 D 7305564066). 송금은 실제 API로
 * 남기고, 연결 전 자리는 행을 바로 바꾼 뒤 연결 후속({@link ConnectionFollowUp#onConnected})을 부른다. 공유 그만두기·다시 공유는
 * {@link SharingService}로 부른다. 응답 요청은 진짜 DB({@code JpaWaitService})가 받는다.
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TransferAwaitingConfirmTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private TransferAwaitingConfirm port;
  @Autowired private List<MoneyAwaitingConfirm> all;
  @Autowired private ConnectionFollowUp followUp;
  @Autowired private ActionRequestContext requestContext;
  @Autowired private SharingService sharing;

  @Value("${terms.version.share-consent}")
  private String shareConsent;

  private MoneyAgendaFixture f;
  private UUID settlement;

  @BeforeEach
  void setUp() throws Exception {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    settlement =
        created(
            mvc.perform(
                post("/api/rooms/{id}/settlement", f.room)
                    .with(loginAs(f.landlord))
                    .header("Idempotency-Key", "open-" + Uuids.v7())));
  }

  @Test
  void 부르는_쪽이_받는_구현으로_등록된다() {
    assertThat(all).contains(port);
  }

  @Test
  void 수령_확인이_아닌_송금_대상이나_송금이_아닌_수령_확인은_만들지_않는다() {
    RequestTarget payment = RequestTarget.of(TargetKind.PAYMENT, UUID.randomUUID());

    assertThatThrownBy(
            () -> new MoneyAwaiting(RequestKind.RECEIPT_CONFIRM, payment, PartySide.LANDLORD))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void LINK_1e_연결_전에_남긴_송금은_연결하면_수령_확인_요청을_연다() throws Exception {
    disconnectTenant();
    UUID transfer = created(transfer(f.landlord, "REFUND", 9_845_000));
    assertThat(receipts(transfer)).isEmpty();

    connectTenant();
    // 송금에는 공개 시각 칸이 없어 markShown은 아무것도 하지 않는다
    assertThat(read(PartySide.TENANT))
        .containsExactly(
            new MoneyAwaiting(
                RequestKind.RECEIPT_CONFIRM,
                RequestTarget.of(TargetKind.SETTLEMENT_TRANSFER, transfer),
                PartySide.LANDLORD));
    connect(tenantParty());

    assertThat(receipts(transfer)).containsExactly(tuple("WAITING", null, "LANDLORD"));
  }

  @Test
  void CONS_3j_공유_중단_동안_남긴_송금은_다시_공유하면_수령_확인_요청을_연다() throws Exception {
    sharing.stop(f.room, f.tenant, "stop-" + Uuids.v7());
    UUID transfer = created(transfer(f.landlord, "REFUND", 9_845_000));
    assertThat(receipts(transfer)).isEmpty();

    resume(f.tenant);

    assertThat(receipts(transfer)).containsExactly(tuple("WAITING", null, "LANDLORD"));
  }

  @Test
  void CONS_3j_공유_중단으로_닫힌_수령_확인은_다시_공유해도_되살리지_않는다() throws Exception {
    UUID transfer = created(transfer(f.landlord, "REFUND", 9_845_000));
    sharing.stop(f.room, f.tenant, "stop-" + Uuids.v7());
    assertThat(read(PartySide.TENANT)).isEmpty();

    resume(f.tenant);

    assertThat(receipts(transfer)).containsExactly(tuple("CLOSED", "SHARING_STOPPED", "LANDLORD"));
  }

  @Test
  void 연결을_되풀이해도_한_번_연_수령_확인은_다시_주지_않는다() throws Exception {
    disconnectTenant();
    UUID transfer = created(transfer(f.landlord, "REFUND", 9_845_000));
    connectTenant();
    connect(tenantParty());

    assertThat(read(PartySide.TENANT)).isEmpty();
    connect(tenantParty());
    assertThat(receipts(transfer)).containsExactly(tuple("WAITING", null, "LANDLORD"));
  }

  @Test
  void 이미_답한_송금과_받는_측이_남긴_송금은_주지_않는다() throws Exception {
    disconnectTenant();
    UUID answered = created(transfer(f.landlord, "REFUND", 9_845_000));
    created(transfer(f.landlord, "REFUND", 100));
    connectTenant();
    // 연결 후속을 부르지 않았으니 둘 다 요청이 없다. 하나는 세입자가 먼저 답한다
    respond(f.tenant, answered).andExpect(status().isOk());
    // 받는 측(세입자) 자신의 송금은 상대가 답할 것이라 세입자에게 주지 않는다
    created(transfer(f.tenant, "EXTRA", 50_000));

    assertThat(read(PartySide.TENANT))
        .extracting(MoneyAwaiting::target)
        .extracting(RequestTarget::id)
        .doesNotContain(answered)
        .hasSize(1);
  }

  // ---- 준비물 ----

  private List<MoneyAwaiting> read(PartySide recipient) {
    return inTransaction(() -> port.of(f.room, recipient));
  }

  private void connect(UUID party) {
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);
    inTransaction(() ->
        RequestContextTestSupport.within(
            requestContext, at, () -> followUp.onConnected(f.room, party)));
  }

  private void resume(UUID member) {
    sharing.resume(
        f.room,
        member,
        "resume-" + Uuids.v7(),
        shareConsent,
        sharing.preview(f.room, member).recordCount());
  }

  private <T> T inTransaction(Supplier<T> work) {
    return new TransactionTemplate(transactionManager).execute(status -> work.get());
  }

  private ResultActions transfer(UUID member, String direction, long amount) throws Exception {
    return mvc.perform(
        post("/api/settlements/{id}/transfers", settlement)
            .with(loginAs(member))
            .header("Idempotency-Key", "transfer-" + Uuids.v7())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"direction\":\""
                    + direction
                    + "\",\"amount\":"
                    + amount
                    + ",\"paidOn\":\"2026-11-28\"}"));
  }

  private ResultActions respond(UUID member, UUID transfer) throws Exception {
    return mvc.perform(
        post("/api/settlement-transfers/{id}/respond", transfer)
            .with(loginAs(member))
            .header("Idempotency-Key", "respond-" + Uuids.v7())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"));
  }

  private List<org.assertj.core.groups.Tuple> receipts(UUID transfer) {
    return jdbc
        .queryForList(
            "SELECT status, closed_reason, requested_by_side FROM state.response_request"
                + " WHERE kind = 'RECEIPT_CONFIRM' AND settlement_transfer_id = ?"
                + " ORDER BY created_at",
            transfer)
        .stream()
        .map(r -> tuple(r.get("status"), r.get("closed_reason"), r.get("requested_by_side")))
        .toList();
  }

  private UUID tenantParty() {
    return jdbc.queryForObject(
        "SELECT id FROM state.party WHERE room_record_id = ? AND side = 'TENANT'",
        UUID.class,
        f.room);
  }

  /** 세입자 자리를 초대만 된 자리로 둔다(연결 전, 03 1-4). */
  private void disconnectTenant() {
    jdbc.update(
        "UPDATE state.party SET status = 'INVITED', member_id = NULL, connected_at = NULL"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        f.room);
  }

  /** 세입자가 연결한다(연결 저장은 room이 맡으므로 행만 바꿈). */
  private void connectTenant() {
    jdbc.update(
        "UPDATE state.party SET status = 'CONNECTED', member_id = ?, connected_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = 'TENANT'",
        f.tenant,
        f.room);
  }

  private static UUID created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }
}
