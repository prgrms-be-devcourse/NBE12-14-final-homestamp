package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.seen;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.MoneyAwaitingConfirm;
import com.chilsuitjo.back.payment.dto.PayeeRequest;
import com.chilsuitjo.back.payment.dto.PayerRequest;
import com.chilsuitjo.back.payment.dto.PaymentCreateRequest;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.payment.service.PaymentAwaitingConfirm;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.payment.service.PaymentService;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.room.service.RoomAccessService;
import com.chilsuitjo.back.room.service.SharingService;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 연결·다시 공유 때 열 돈 확인 요청 포트({@link MoneyAwaitingConfirm}, 06 LINK-1e·CONS-3j·3k, #471)의
 * payment·proposal 구현을 진짜 DB 응답 요청({@code JpaWaitService})과 pipeline으로 본다. 지불·제안은 실제 API로 남기고, 연결 전 자리는
 * 행을 바로 바꾼다(그 흐름은 room이 맡음). 공유 그만두기·다시 공유는 {@link SharingService}로 부른다(요청 닫힌 시각이 행동 시각과 같아야
 * 제안 판정을 볼 수 있음).
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MoneyAwaitingConfirmTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private PaymentFixtures confirmedPayments;
  @Autowired private PaymentService payments;
  @Autowired private RoomAccessService access;
  @Autowired private PaymentAwaitingConfirm paymentPort;
  @Autowired private ProposalAwaitingConfirm proposalPort;
  @Autowired private List<MoneyAwaitingConfirm> all;
  @Autowired private SharingService sharing;

  @Value("${terms.version.share-consent}")
  private String shareConsent;

  private MoneyAgendaFixture f;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
  }

  @Test
  void 부르는_쪽이_받는_구현으로_둘_다_등록된다() {
    assertThat(all).contains(paymentPort, proposalPort);
  }

  @Test
  void LINK_1e_연결_전에_남긴_지불은_연결하면_금액_확인_요청_후보이고_공개_시각이_채워진다() {
    disconnectLandlord();
    UUID payment = record(f.tenant, 30_000);
    assertThat(firstShownAt(payment)).isNull();
    connectLandlord();
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);

    List<MoneyAwaiting> found = read();
    inTransaction(() -> paymentPort.markShown(f.room, PartySide.LANDLORD, at));

    assertThat(found)
        .containsExactly(
            new MoneyAwaiting(
                RequestKind.AMOUNT_CONFIRM,
                RequestTarget.of(TargetKind.PAYMENT, payment),
                PartySide.TENANT));
    assertThat(firstShownAt(payment)).isEqualTo(at);
  }

  @Test
  void 요청이_이미_있었던_지불과_받는_측이_남긴_지불은_주지_않는다() {
    // 연결된 상대에게 남기면 만들 때 요청이 열린다. 닫힌 요청을 되살리지 않는다(CONS-3j)
    record(f.tenant, 30_000);
    disconnectLandlord();
    connectLandlord();
    // 받는 측(집주인) 자신의 지불은 상대가 답할 것이라 주지 않는다
    record(f.landlord, 10_000);

    assertThat(read()).isEmpty();
  }

  @Test
  void LINK_1e_연결_전에_낸_기다리는_안은_연결하면_제안_요청_후보다() throws Exception {
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    disconnectLandlord();
    f.proposed(f.tenant, "p1", split(82_000, 0));
    connectLandlord();

    assertThat(read())
        .containsExactly(
            new MoneyAwaiting(
                RequestKind.PROPOSAL,
                RequestTarget.of(TargetKind.REPAIR_CASE, f.repair),
                PartySide.TENANT));
  }

  @Test
  void 다시_공유할_때_공유_중단으로_닫힌_안은_묻지_않고_중단_동안_바꾼_안은_묻는다() throws Exception {
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID before = f.proposed(f.tenant, "p1", split(82_000, 0));
    sharing.stop(f.room, f.landlord, "stop-" + Uuids.v7());

    // 그만둘 때 공유 중단으로 닫힌 요청의 안은 이미 물은 안이다(03 1-4 "닫힌 것 포함", CONS-3j)
    assertThat(read()).isEmpty();

    f.propose(f.tenant, "p2", seen(split(60_000, 22_000), before)).andExpect(status().isCreated());

    // 바꾼 안은 만든 뒤 연 요청이 없다(요청 이력 기준, #727 C 리뷰)
    assertThat(read())
        .containsExactly(
            new MoneyAwaiting(
                RequestKind.PROPOSAL,
                RequestTarget.of(TargetKind.REPAIR_CASE, f.repair),
                PartySide.TENANT));
  }

  @Test
  void CONS_3j_다시_공유하면_중단_동안_바꾼_안의_제안_요청을_새로_연다() throws Exception {
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID before = f.proposed(f.tenant, "p1", split(82_000, 0));
    sharing.stop(f.room, f.landlord, "stop-" + Uuids.v7());
    f.propose(f.tenant, "p2", seen(split(60_000, 22_000), before)).andExpect(status().isCreated());

    sharing.resume(
        f.room,
        f.landlord,
        "resume-" + Uuids.v7(),
        shareConsent,
        sharing.preview(f.room, f.landlord).recordCount());

    // 공유 중단으로 닫힌 옛 요청은 그대로 두고, 바꾼 안을 묻는 요청을 새로 연다(되살리지 않음)
    assertThat(
            jdbc.queryForList(
                "SELECT status, closed_reason, requested_by_side FROM state.response_request"
                    + " WHERE kind = 'PROPOSAL' AND repair_case_id = ? ORDER BY created_at",
                f.repair))
        .extracting(
            row -> row.get("status"),
            row -> row.get("closed_reason"),
            row -> row.get("requested_by_side"))
        .containsExactly(
            tuple("CLOSED", "SHARING_STOPPED", "TENANT"), tuple("WAITING", null, "TENANT"));
  }

  @Test
  void 다시_공유할_때_그만두기_전_안이_그대로면_제안_요청을_열지_않는다() throws Exception {
    confirmedPayments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    f.proposed(f.tenant, "p1", split(82_000, 0));
    sharing.stop(f.room, f.landlord, "stop-" + Uuids.v7());

    sharing.resume(
        f.room,
        f.landlord,
        "resume-" + Uuids.v7(),
        shareConsent,
        sharing.preview(f.room, f.landlord).recordCount());

    assertThat(
            jdbc.queryForList(
                "SELECT status FROM state.response_request"
                    + " WHERE kind = 'PROPOSAL' AND repair_case_id = ?",
                String.class,
                f.repair))
        .containsExactly("CLOSED");
  }

  // ---- 준비물 ----

  /** 두 구현을 부르는 쪽처럼 모두 불러 합친다(집주인이 받는 측). */
  private List<MoneyAwaiting> read() {
    List<MoneyAwaiting> found = new ArrayList<>();
    inTransaction(() -> {
      found.addAll(paymentPort.of(f.room, PartySide.LANDLORD));
      found.addAll(proposalPort.of(f.room, PartySide.LANDLORD));
    });
    return found;
  }

  private void inTransaction(Runnable work) {
    new TransactionTemplate(transactionManager).executeWithoutResult(status -> work.run());
  }

  /** 실제 지불 기록(MONEY-1). 기록한 회원이 업체에 낸 돈이다. */
  private UUID record(UUID memberId, long amount) {
    var recorder = access.require(f.room, memberId);
    return payments
        .record(
            recorder,
            "pay-" + Uuids.v7(),
            f.repair,
            new PaymentCreateRequest(
                new PayerRequest(PayerKind.valueOf(recorder.side().name()), null),
                new PayeeRequest(PayeeKind.VENDOR, null),
                amount,
                LocalDate.of(2026, 11, 27),
                null,
                List.of(),
                true))
        .id();
  }

  /** 집주인 자리를 초대만 된 자리로 둔다(연결 전, 03 1-4). */
  private void disconnectLandlord() {
    jdbc.update(
        "UPDATE state.party SET status = 'INVITED', member_id = NULL, connected_at = NULL"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        f.room);
  }

  /** 집주인이 연결한다(연결 저장은 room이 맡으므로 행만 바꿈). */
  private void connectLandlord() {
    jdbc.update(
        "UPDATE state.party SET status = 'CONNECTED', member_id = ?, connected_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        f.landlord,
        f.room);
  }

  private Instant firstShownAt(UUID payment) {
    Timestamp at =
        jdbc.queryForObject(
            "SELECT first_shown_at FROM state.payment WHERE id = ?", Timestamp.class, payment);
    return at == null ? null : at.toInstant();
  }
}
