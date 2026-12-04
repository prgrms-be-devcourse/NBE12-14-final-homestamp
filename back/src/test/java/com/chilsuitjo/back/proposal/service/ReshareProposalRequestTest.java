package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.seen;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.Answer;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.global.common.dto.RespondRequest;
import com.chilsuitjo.back.payment.dto.PayeeRequest;
import com.chilsuitjo.back.payment.dto.PayerRequest;
import com.chilsuitjo.back.payment.dto.PaymentCreateRequest;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.payment.service.PaymentService;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.room.dto.RoomAccess;
import com.chilsuitjo.back.room.service.RoomAccessService;
import com.chilsuitjo.back.room.service.SharingService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

/**
 * 다시 공유할 때 돈 안건의 제안 요청({@code PROPOSAL})을 요청 이력 기준으로 여는지(06 CONS-3j·3k, 03 1-4 "다시 공유한 뒤 새 확인 요청",
 * #471 A 7297501920·7299778721). 공유 그만두기·다시 공유는 {@link SharingService}로, 안은 실제 API로 남기고 요청은 진짜 DB
 * 응답 요청({@code JpaWaitService})으로 본다.
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReshareProposalRequestTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private SharingService sharing;
  @Autowired private PaymentFixtures confirmedPayments;
  @Autowired private PaymentService payments;
  @Autowired private RoomAccessService access;

  @Value("${terms.version.share-consent}")
  private String shareConsent;

  private MoneyAgendaFixture f;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
  }

  // ---- 수리비 부담 ----

  @Test
  void 차례로_그만둔_뒤_남은_안은_나머지가_다시_공유할_때_요청을_연다() throws Exception {
    // t1 집주인 그만둠 → t2 세입자가 안을 냄(요청 없음) → t3 세입자도 그만둠 → t4 집주인 다시 공유 → t5 세입자 다시 공유
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    stop(f.landlord);
    f.proposed(f.tenant, "p1", split(82_000, 0));
    assertThat(proposalRequests()).isEmpty();
    stop(f.tenant);

    resume(f.landlord);
    // t4: 세입자의 제한이 남아 묻지 않는다
    assertThat(proposalRequests()).isEmpty();

    resume(f.tenant);
    // t5: 받는 측은 다시 공유하지 않은 집주인이지만 두 측 모두로 부르므로 연다
    assertThat(proposalRequests())
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
  }

  @Test
  void 그만둔_동안_낸_안은_다시_공유하면_요청이_열린다() throws Exception {
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    stop(f.landlord);
    f.proposed(f.tenant, "p1", split(82_000, 0));

    resume(f.landlord);

    assertThat(proposalRequests())
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
  }

  @Test
  void 그만두기_전에_물은_안은_다시_공유해도_묻지_않는다() throws Exception {
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    f.proposed(f.tenant, "p1", split(82_000, 0)); // 연결된 상대라 바로 요청이 열린다
    stop(f.landlord);

    resume(f.landlord);

    // 공유 중단으로 닫힌 요청을 되살리지 않는다(03 1-4 "닫힌 것 포함", CONS-3j)
    assertThat(proposalRequests())
        .extracting(row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactly(tuple("CLOSED", "SHARING_STOPPED"));
  }

  @Test
  void 그만두기_전에_바꾼_안도_같은_요청으로_물었으니_다시_공유해도_묻지_않는다() throws Exception {
    // 연결된 동안 [바꾸기]는 새 요청 대신 같은 요청에 묶는다(restart). 연 시각은 첫 안이지만 바꾼 안을 묻던 요청이다
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID first = f.proposed(f.tenant, "p1", split(82_000, 0));
    f.propose(f.tenant, "p2", seen(split(60_000, 22_000), first)).andExpect(status().isCreated());
    assertThat(proposalRequests()).hasSize(1);
    stop(f.landlord);

    resume(f.landlord);

    assertThat(proposalRequests())
        .extracting(row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactly(tuple("CLOSED", "SHARING_STOPPED"));
  }

  @Test
  void 그만둔_동안_바꾼_안은_다시_공유하면_새_요청이_열린다() throws Exception {
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID first = f.proposed(f.tenant, "p1", split(82_000, 0));
    stop(f.landlord);
    f.propose(f.tenant, "p2", seen(split(60_000, 22_000), first)).andExpect(status().isCreated());

    resume(f.landlord);

    assertThat(proposalRequests())
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactlyInAnyOrder(tuple("CLOSED", "TENANT"), tuple("WAITING", "TENANT"));
  }

  @Test
  void 다시_공유한_사람이_낸_안은_다시_공유해도_자기에게_묻지_않는다() throws Exception {
    // 그만두기 전에 집주인이 낸 안에 세입자가 답하지 않은 채 집주인이 그만뒀다. 요청은 공유 중단으로 닫혔다
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    f.proposed(f.landlord, "p1", split(82_000, 0));
    stop(f.landlord);

    resume(f.landlord);

    assertThat(proposalRequests())
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("CLOSED", "LANDLORD"));
  }

  // ---- 정산 항목·보증금 ----

  @Test
  void 그만둔_동안_넣은_정산_항목_안은_다시_공유하면_요청이_열린다() throws Exception {
    UUID settlement = openSettlement();
    stop(f.landlord);
    UUID item = addItem(settlement, f.tenant, "DEDUCT", "청소비", 30_000, "퇴거 청소");
    assertThat(itemRequests(item)).isEmpty();

    resume(f.landlord);

    assertThat(itemRequests(item))
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
  }

  @Test
  void 그만둔_동안_수리_건_금액이_바뀌어_붙은_정산_항목_안은_다시_공유하면_요청이_열린다() throws Exception {
    // #713 리뷰 6124658615: 수리 건 출처 정산 항목은 수리 건 금액이 바뀌면 서버가 새 안을 붙인다
    UUID settlement = openSettlement();
    agreedRepairCandidate();
    UUID item = includeRepairCandidate(settlement);
    agreeWaiting(item, f.tenant);
    UUID payment = recordToCounterpart(f.landlord, 65_000);
    stop(f.landlord);

    // 남은 세입자가 맞아요: 오갈 금액이 없어져 세입자 측 빼기 안이 붙지만 그만둔 집주인에게는 묻지 않는다
    payments.respond(
        payment, f.tenant, "to-counterpart-ack", new RespondRequest(Answer.ACK, null, 1));
    UUID waiting = waitingOf(item);
    assertThat(
            jdbc.queryForMap("SELECT proposed_by_side FROM record.proposal WHERE id = ?", waiting))
        .containsEntry("proposed_by_side", "TENANT");
    assertThat(itemRequests(item))
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("ANSWERED", "LANDLORD"));

    resume(f.landlord);

    assertThat(itemRequests(item))
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactlyInAnyOrder(tuple("ANSWERED", "LANDLORD"), tuple("WAITING", "TENANT"));
  }

  @Test
  void 그만둔_동안_서버가_바꾼_안은_옛_미확인_요청을_닫고_다시_공유하면_새_요청이_열린다() throws Exception {
    UUID settlement = openSettlement();
    agreedRepairCandidate();
    UUID item = includeRepairCandidate(settlement);
    UUID first = waitingOf(item);
    jdbc.update(
        "UPDATE state.response_request SET status = 'UNCONFIRMED', solo_reason = 'UNCONFIRMED'"
            + " WHERE settlement_item_id = ? AND kind = 'PROPOSAL'",
        item);
    UUID change = f.proposed(f.tenant, "p-burden-change", split(50_000, 15_000));
    stop(f.tenant);
    assertThat(itemRequests(item))
        .extracting(row -> row.get("status"))
        .containsExactly("UNCONFIRMED");

    f.agree(change, f.landlord, "a-burden-change").andExpect(status().isOk());

    UUID waiting = waitingOf(item);
    assertThat(waiting).isNotEqualTo(first);
    assertThat(
            jdbc.queryForObject(
                "SELECT replaces_id FROM record.proposal WHERE id = ?", UUID.class, waiting))
        .isEqualTo(first);
    assertThat(itemRequests(item))
        .extracting(row -> row.get("status"), row -> row.get("closed_reason"))
        .containsExactly(tuple("CLOSED", "SHARING_STOPPED"));

    resume(f.tenant);

    assertThat(itemRequests(item))
        .extracting(
            row -> row.get("status"),
            row -> row.get("closed_reason"),
            row -> row.get("requested_by_side"))
        .containsExactly(
            tuple("CLOSED", "SHARING_STOPPED", "LANDLORD"), tuple("WAITING", null, "LANDLORD"));
  }

  @Test
  void 그만둔_동안_낸_보증금_안은_다시_공유하면_요청이_열린다() throws Exception {
    UUID settlement = openSettlement();
    stop(f.landlord);
    depositProposal(settlement, f.tenant, 10_000_000);
    assertThat(depositRequests(settlement)).isEmpty();

    resume(f.landlord);

    assertThat(depositRequests(settlement))
        .extracting(row -> row.get("status"), row -> row.get("requested_by_side"))
        .containsExactly(tuple("WAITING", "TENANT"));
  }

  @Test
  void 정산_완료_뒤_다시_공유하면_정산_항목_안을_묻지_않는다() throws Exception {
    // CONS-3i
    UUID settlement = openSettlement();
    stop(f.landlord);
    UUID item = addItem(settlement, f.tenant, "DEDUCT", "청소비", 30_000, "퇴거 청소");
    roomStatus("SETTLED");

    resume(f.landlord);

    assertThat(itemRequests(item)).isEmpty();
  }

  @Test
  void 거주_종료_뒤_다시_공유하면_정산_항목_안과_수리비_안을_묻는다() throws Exception {
    // 03 1-4 "다시 공유한 뒤 새 확인 요청": 정산을 마무리하는 요청이라 거주 종료 뒤에도 연다
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID settlement = openSettlement();
    stop(f.landlord);
    UUID item = addItem(settlement, f.tenant, "DEDUCT", "청소비", 30_000, "퇴거 청소");
    f.proposed(f.tenant, "p1", split(82_000, 0));
    roomStatus("ENDED");

    resume(f.landlord);

    assertThat(itemRequests(item)).extracting(row -> row.get("status")).containsExactly("WAITING");
    assertThat(proposalRequests()).extracting(row -> row.get("status")).containsExactly("WAITING");
  }

  // ---- 도우미 ----

  private void stop(UUID member) {
    sharing.stop(f.room, member, "stop-" + Uuids.v7());
  }

  private void resume(UUID member) {
    sharing.resume(
        f.room,
        member,
        "resume-" + Uuids.v7(),
        shareConsent,
        sharing.preview(f.room, member).recordCount());
  }

  /** 이 수리 건 안건의 제안 요청. */
  private List<Map<String, Object>> proposalRequests() {
    return jdbc.queryForList(
        "SELECT status, closed_reason, requested_by_side FROM state.response_request"
            + " WHERE repair_case_id = ? AND kind = 'PROPOSAL' ORDER BY created_at, id",
        f.repair);
  }

  private List<Map<String, Object>> itemRequests(UUID item) {
    return jdbc.queryForList(
        "SELECT status, closed_reason, requested_by_side FROM state.response_request"
            + " WHERE settlement_item_id = ? AND kind = 'PROPOSAL' ORDER BY created_at, id",
        item);
  }

  private List<Map<String, Object>> depositRequests(UUID settlement) {
    return jdbc.queryForList(
        "SELECT status, closed_reason, requested_by_side FROM state.response_request"
            + " WHERE settlement_id = ? AND kind = 'PROPOSAL' ORDER BY created_at, id",
        settlement);
  }

  private void roomStatus(String status) {
    jdbc.update(
        "UPDATE state.room_record SET status = ?, ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CASE WHEN ? = 'SETTLED' THEN CURRENT_TIMESTAMP END WHERE id = ?",
        status,
        status,
        f.room);
  }

  private UUID openSettlement() throws Exception {
    return created(
        mvc.perform(
            post("/api/rooms/{id}/settlement", f.room)
                .with(loginAs(f.landlord))
                .header("Idempotency-Key", "open-" + Uuids.v7())));
  }

  private UUID addItem(
      UUID settlement, UUID member, String direction, String category, long amount, String reason)
      throws Exception {
    return created(
        mvc.perform(
            post("/api/settlements/{id}/items", settlement)
                .with(loginAs(member))
                .header("Idempotency-Key", "item-" + Uuids.v7())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"direction":"%s","category":"%s","amount":%d,"reason":"%s"}
                    """
                        .formatted(direction, category, amount, reason))));
  }

  /** 수리 건 후보 넣기({@code repairCaseId}만 보냄, #513). 집주인이 넣는다. */
  private UUID includeRepairCandidate(UUID settlement) throws Exception {
    return created(
        mvc.perform(
            post("/api/settlements/{id}/items", settlement)
                .with(loginAs(f.landlord))
                .header("Idempotency-Key", "include-" + Uuids.v7())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"repairCaseId\":\"" + f.repair + "\"}")));
  }

  private void depositProposal(UUID settlement, UUID member, long amount) throws Exception {
    created(
        mvc.perform(
            post("/api/settlements/{id}/deposit-proposals", settlement)
                .with(loginAs(member))
                .header("Idempotency-Key", "deposit-" + Uuids.v7())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":" + amount + "}")));
  }

  private void agreeWaiting(UUID item, UUID member) throws Exception {
    mvc.perform(
            post("/api/proposals/{id}/agree", waitingOf(item))
                .with(loginAs(member))
                .header("Idempotency-Key", "agree-" + Uuids.v7()))
        .andExpect(status().isOk());
  }

  private UUID waitingOf(UUID item) {
    return jdbc.queryForObject(
        "SELECT current_proposal_id FROM state.settlement_item WHERE id = ?", UUID.class, item);
  }

  /** 집주인 부담 65,000을 세입자가 업체에 냈고 둘이 합의했다(후보 "집주인 → 세입자 65,000", SET-2a). */
  private void agreedRepairCandidate() throws Exception {
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 65_000);
    UUID proposal = f.proposed(f.landlord, "p-burden", split(65_000, 0));
    f.agree(proposal, f.tenant, "a-burden").andExpect(status().isOk());
    // 처리 완료면 누가 끝냈는지가 함께 있어야 한다(V1 CHECK status = DONE ⇔ closed_by)
    jdbc.update(
        "UPDATE state.repair_case SET status = 'DONE', closed_by = 'BOTH' WHERE id = ?", f.repair);
  }

  /** 한 당사자가 상대 당사자에게 보낸 돈을 남긴다(상대 확인 전). */
  private UUID recordToCounterpart(UUID payer, long amount) {
    RoomAccess recorder = access.require(f.room, payer);
    return payments
        .record(
            recorder,
            "to-counterpart-" + Uuids.v7(),
            f.repair,
            new PaymentCreateRequest(
                new PayerRequest(PayerKind.valueOf(recorder.side().name()), null),
                new PayeeRequest(PayeeKind.COUNTERPART, null),
                amount,
                LocalDate.of(2026, 11, 28),
                null,
                List.of(),
                true))
        .id();
  }

  private static UUID created(ResultActions result) throws Exception {
    String body =
        result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }
}
