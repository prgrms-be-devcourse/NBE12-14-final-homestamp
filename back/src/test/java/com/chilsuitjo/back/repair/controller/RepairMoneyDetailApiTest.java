package com.chilsuitjo.back.repair.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.idOf;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.seen;
import static com.chilsuitjo.back.proposal.MoneyAgendaFixture.split;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.service.PaymentFixtures;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.proposal.service.ProposalService;
import com.jayway.jsonpath.JsonPath;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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
 * 수리 건 상세의 돈 영역({@code GET /api/repair-cases/{id}}의 {@code money}, #545)을 실제 API로 만든 지불·제안으로 본다.
 *
 * <p>기대값: 06 4-6 {@code money}(지불 목록, 합의한 안·기다리는 안·마지막 안, 버튼), 06 4-8 {@code items}와 같은 이름, 06
 * MONEY-3d(합의 뒤 바꾸자는 안은 합의와 함께), MONEY-3g(수리비 안은 합의 없이도 거둠), 03 6-6 9번·불변식 18(공유를 그만둔 뒤에는 그 시각까지의
 * 행동과 보는 사람 자신의 행동만), decisions 2026-11-24(버튼은 실제 요청과 같은 판단).
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import({TestcontainersConfiguration.class, PaymentFixtures.class})
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepairMoneyDetailApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PaymentFixtures payments;
  @Autowired private ProposalService proposals;
  @Autowired private PlatformTransactionManager transactionManager;

  private MoneyAgendaFixture f;

  /** 보는 수리 건. 공유 중단 테스트는 다시 계산할 등록 행동이 있어야 해서 API로 등록한 건으로 바꾼다({@link #registered}). */
  private UUID repair;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
    repair = f.repair;
  }

  @Test
  void 제안이_여러_개여도_상세와_요약은_각각_줄_목록을_한_번만_읽는다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID first = proposed(f.landlord, "p1", split(82_000, 0));
    UUID latest = proposed(f.landlord, "p2", seen(split(60_000, 22_000), first));
    var expectedBriefs =
        List.of(
            proposals.brief(f.room, first).orElseThrow(),
            proposals.brief(f.room, latest).orElseThrow());

    Logger logger = (Logger) LoggerFactory.getLogger("org.hibernate.SQL");
    Level previousLevel = logger.getLevel();
    ListAppender<ILoggingEvent> sql = new ListAppender<>();
    sql.start();
    logger.addAppender(sql);
    logger.setLevel(Level.DEBUG);
    try {
      detail(f.tenant)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.money.waiting.proposalId").value(latest.toString()))
          .andExpect(jsonPath("$.money.waiting.lines[*].kind", contains("LANDLORD", "TENANT")))
          .andExpect(jsonPath("$.money.waiting.lines[*].amount", contains(60_000, 22_000)));
      assertThat(proposalLineSelects(sql)).isEqualTo(1);

      synchronized (sql) {
        sql.list.clear();
      }
      assertThat(proposals.briefs(f.room, f.agenda())).isEqualTo(expectedBriefs);
      assertThat(proposalLineSelects(sql)).isEqualTo(1);
    } finally {
      logger.setLevel(previousLevel);
      logger.detachAppender(sql);
      sql.stop();
    }
  }

  /**
   * 버튼 판단에 쓰는 SUM은 빼고 제안 줄 목록을 읽는 SQL만 센다. 스케줄러 같은 다른 스레드도 같은 appender에 쓰므로, {@code doAppend}와 같은
   * 잠금을 잡고 복사본을 센다.
   */
  private long proposalLineSelects(ListAppender<ILoggingEvent> sql) {
    List<ILoggingEvent> events;
    synchronized (sql) {
      events = List.copyOf(sql.list);
    }
    return events.stream()
        .filter(event -> event.getThreadName().equals(Thread.currentThread().getName()))
        .map(ILoggingEvent::getFormattedMessage)
        .filter(query -> query.contains(" from record.proposal_line ") && !query.contains("sum("))
        .count();
  }

  @Test
  void 지불과_기다리는_안이_상세에_보이고_버튼은_측마다_다르다() throws Exception {
    UUID confirmed = payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID pending = recordPayment(f.landlord, "m1", 10_000);
    UUID proposal = f.proposed(f.landlord, "p1", split(60_000, 22_000));

    detail(f.tenant)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.money.status").value("PENDING"))
        .andExpect(jsonPath("$.money.confirmedTotal").value(82_000))
        // 확인 중인 지불은 따로 더해 보인다(03 1-2 "확인 중 +○원")
        .andExpect(jsonPath("$.money.pendingTotal").value(10_000))
        .andExpect(jsonPath("$.money.previousAgreed").value(nullValue()))
        .andExpect(jsonPath("$.money.dispute").value(nullValue()))
        .andExpect(jsonPath("$.money.payments", hasSize(2)))
        .andExpect(jsonPath("$.money.payments[0].id").value(confirmed.toString()))
        .andExpect(jsonPath("$.money.payments[0].payer.kind").value("TENANT"))
        .andExpect(jsonPath("$.money.payments[0].payee.kind").value("VENDOR"))
        .andExpect(jsonPath("$.money.payments[0].recordedBySide").value("TENANT"))
        .andExpect(jsonPath("$.money.payments[0].versionNo").value(1))
        .andExpect(jsonPath("$.money.payments[0].response").value("ACK"))
        .andExpect(jsonPath("$.money.payments[0].confirmedAmount").value(82_000))
        .andExpect(jsonPath("$.money.payments[0].confirmStrength").value("BOTH"))
        .andExpect(jsonPath("$.money.payments[0].responseReason").value(nullValue()))
        .andExpect(jsonPath("$.money.payments[0].respondedAt").value(notNullValue()))
        .andExpect(jsonPath("$.money.payments[0].availableActions", contains("corrections")))
        .andExpect(jsonPath("$.money.payments[1].id").value(pending.toString()))
        .andExpect(jsonPath("$.money.payments[1].amount").value(10_000))
        .andExpect(jsonPath("$.money.payments[1].response").value("PENDING"))
        .andExpect(jsonPath("$.money.payments[1].confirmedAmount").value(nullValue()))
        .andExpect(jsonPath("$.money.payments[1].confirmStrength").value("ONE_SIDE"))
        .andExpect(jsonPath("$.money.payments[1].respondedAt").value(nullValue()))
        .andExpect(jsonPath("$.money.payments[1].photos", empty()))
        .andExpect(jsonPath("$.money.payments[1].availableActions", contains("respond")))
        .andExpect(jsonPath("$.money.agreed").value(nullValue()))
        .andExpect(jsonPath("$.money.last").value(nullValue()))
        .andExpect(jsonPath("$.money.waiting.proposalId").value(proposal.toString()))
        .andExpect(jsonPath("$.money.waiting.proposedBySide").value("LANDLORD"))
        .andExpect(jsonPath("$.money.waiting.noCost").value(false))
        .andExpect(jsonPath("$.money.waiting.round").value(1))
        .andExpect(jsonPath("$.money.waiting.lines", hasSize(2)))
        .andExpect(jsonPath("$.money.waiting.lines[0].kind").value("LANDLORD"))
        .andExpect(jsonPath("$.money.waiting.lines[0].amount").value(60_000))
        .andExpect(jsonPath("$.money.waiting.lines[1].kind").value("TENANT"))
        .andExpect(jsonPath("$.money.waiting.lines[1].amount").value(22_000))
        .andExpect(jsonPath("$.money.waiting.availableActions", contains("agree", "dispute")))
        .andExpect(jsonPath("$.money.availableActions", contains("payments", "proposals")));

    detail(f.landlord)
        .andExpect(jsonPath("$.money.payments[1].availableActions", contains("corrections")))
        .andExpect(jsonPath("$.money.waiting.availableActions", contains("withdraw")))
        .andExpect(jsonPath("$.money.availableActions", contains("payments", "proposals")));
  }

  @Test
  void 고친_내용을_모두_확인하면_부담_합의가_풀리고_공유_중단_뒤에도_상세와_목록이_같다() throws Exception {
    repair = registered();
    UUID payment = payments.confirmed(f.room, repair, f.tenant, f.landlord, 82_000);
    UUID agreed = proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    String requested =
        mvc.perform(
                post("/api/corrections")
                    .with(loginAs(f.tenant))
                    .header("Idempotency-Key", "correct-payment")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"targetKind":"PAYMENT","targetId":"%s","reason":"영수증과 맞췄어요",
                         "changes":[{"field":"amount","newValue":92000},
                                    {"field":"paidOn","newValue":"2026-11-28"}]}
                        """
                            .formatted(payment)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result").value("REQUESTED"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String amountId = JsonPath.read(requested, "$.correctionIds[0]");
    String dateId = JsonPath.read(requested, "$.correctionIds[1]");
    mvc.perform(
            post("/api/corrections/accept-all")
                .with(loginAs(f.landlord))
                .header("Idempotency-Key", "accept-payment-corrections")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"targetKind":"PAYMENT","targetId":"%s","seenVersionNo":1,
                     "correctionIds":["%s","%s"]}
                    """
                        .formatted(payment, amountId, dateId)))
        .andExpect(status().isOk());
    detail(f.tenant)
        .andExpect(jsonPath("$.money.confirmedTotal").value(92_000))
        .andExpect(jsonPath("$.money.status").value("UNDECIDED"))
        .andExpect(jsonPath("$.money.previousAgreed.proposalId").value(agreed.toString()));

    stopSharing(PartySide.TENANT);
    detail(f.tenant)
        .andExpect(jsonPath("$.asOf").value(notNullValue()))
        .andExpect(jsonPath("$.money.payments[0].versionNo").value(3))
        .andExpect(jsonPath("$.money.payments[0].paidOn").value("2026-11-28"))
        .andExpect(jsonPath("$.money.payments[0].amount").value(92_000))
        .andExpect(jsonPath("$.money.confirmedTotal").value(92_000))
        .andExpect(jsonPath("$.money.status").value("UNDECIDED"));
    // 이 테스트에서 등록한 건의 줄만 요청한다. fixture의 기본 수리 건은 등록 행동 없이 만든 행이다.
    mvc.perform(
            get("/api/rooms/{id}/repair-cases", f.room).param("size", "1").with(loginAs(f.tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].id").value(repair.toString()))
        .andExpect(jsonPath("$.items[0].money.status").value("UNDECIDED"));

    jdbc.update(
        """
        UPDATE state.party SET sharing_stopped_at = (
            SELECT created_at - interval '1 microsecond' FROM record.action
            WHERE room_record_id = ? AND idempotency_key = 'accept-payment-corrections'
        ) WHERE room_record_id = ? AND side = 'TENANT'
        """,
        f.room,
        f.room);
    detail(f.tenant)
        .andExpect(jsonPath("$.money.payments[0].versionNo").value(1))
        .andExpect(jsonPath("$.money.payments[0].amount").value(82_000))
        .andExpect(jsonPath("$.money.confirmedTotal").value(82_000))
        .andExpect(jsonPath("$.money.status").value("AGREED"));
  }

  @Test
  void 지불도_제안도_없으면_빈_목록과_null이고_제안_버튼이_있다() throws Exception {
    detail(f.tenant)
        .andExpect(jsonPath("$.money.status").value("UNDECIDED"))
        .andExpect(jsonPath("$.money.confirmedTotal").value(0))
        .andExpect(jsonPath("$.money.payments", empty()))
        .andExpect(jsonPath("$.money.agreed").value(nullValue()))
        .andExpect(jsonPath("$.money.waiting").value(nullValue()))
        .andExpect(jsonPath("$.money.last").value(nullValue()))
        .andExpect(jsonPath("$.money.availableActions", contains("payments", "proposals")));
  }

  @Test
  void MONEY_3d_합의_뒤_바꾸자는_안은_합의와_함께_온다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(first, f.tenant, "a1").andExpect(status().isOk());
    UUID change = f.proposed(f.tenant, "p2", split(60_000, 22_000));

    detail(f.landlord)
        .andExpect(jsonPath("$.money.status").value("AGREED"))
        .andExpect(jsonPath("$.money.agreed.proposalId").value(first.toString()))
        .andExpect(jsonPath("$.money.agreed.proposedBySide").value("LANDLORD"))
        .andExpect(jsonPath("$.money.agreed.lines", hasSize(1)))
        .andExpect(jsonPath("$.money.agreed.lines[0].amount").value(82_000))
        .andExpect(jsonPath("$.money.waiting.proposalId").value(change.toString()))
        .andExpect(jsonPath("$.money.waiting.availableActions", contains("agree", "dispute")))
        .andExpect(jsonPath("$.money.last").value(nullValue()));
  }

  @Test
  void 이견_뒤에는_합의도_기다림도_없고_마지막_안이_보인다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID first = f.proposed(f.landlord, "p1", split(82_000, 0));
    UUID second = f.proposed(f.landlord, "p2", seen(split(60_000, 22_000), first));
    f.dispute(second, f.tenant, "d1", "금액이 달라요").andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.money.status").value("DISPUTE"))
        .andExpect(jsonPath("$.money.agreed").value(nullValue()))
        .andExpect(jsonPath("$.money.waiting").value(nullValue()))
        .andExpect(jsonPath("$.money.last.proposalId").value(second.toString()))
        .andExpect(jsonPath("$.money.last.lines", hasSize(2)))
        .andExpect(jsonPath("$.money.availableActions", contains("payments", "proposals")));
  }

  @Test
  void 비용_없음_안은_줄이_비고_noCost다() throws Exception {
    UUID proposal = f.proposed(f.tenant, "p1", MoneyAgendaFixture.noCost());

    detail(f.tenant)
        .andExpect(jsonPath("$.money.waiting.proposalId").value(proposal.toString()))
        .andExpect(jsonPath("$.money.waiting.noCost").value(true))
        .andExpect(jsonPath("$.money.waiting.lines", empty()))
        .andExpect(jsonPath("$.money.waiting.availableActions", contains("withdraw")));
    assertThat(proposals.briefs(f.room, f.agenda()))
        .containsExactly(proposals.brief(f.room, proposal).orElseThrow());
  }

  @Test
  void 지불에_남긴_이견의_사유와_시각이_보이고_합계에는_들지_않는다() throws Exception {
    // 보류·이견은 지불마다 응답과 사유가 따로 보인다(03 1-2 "금액", 03 F)
    UUID payment = recordPayment(f.tenant, "m1", 30_000);
    mvc.perform(
            post("/api/payments/{id}/respond", payment)
                .with(loginAs(f.landlord))
                .header("Idempotency-Key", "r1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"answer\":\"DISPUTE\",\"reason\":\"영수증과 금액이 달라요\",\"seenVersionNo\":1}"))
        .andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.money.payments[0].response").value("DISPUTE"))
        .andExpect(jsonPath("$.money.payments[0].responseReason").value("영수증과 금액이 달라요"))
        .andExpect(jsonPath("$.money.payments[0].respondedAt").value(notNullValue()))
        .andExpect(jsonPath("$.money.payments[0].confirmStrength").value("ONE_SIDE"))
        .andExpect(jsonPath("$.money.confirmedTotal").value(0))
        .andExpect(jsonPath("$.money.pendingTotal").value(0));
  }

  @Test
  void 기다리는_안의_합이_확인된_합과_다르면_동의_버튼이_없다() throws Exception {
    // 보통은 지불 확인 때 rebase가 그 안을 닫는다. 버튼이 실제 동의와 같은 합계 검사를 보는지 보려고, rebase 없이 확인된 합만 바꾼 상태를 행으로
    // 만든다(남긴 지불을 맞아요로 바꿈)
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID extra = recordPayment(f.landlord, "m1", 10_000);
    f.proposed(f.landlord, "p1", split(82_000, 0));
    jdbc.update(
        "UPDATE state.payment SET response = 'ACK', confirmed_version_id = current_version_id"
            + " WHERE id = ?",
        extra);

    detail(f.tenant)
        .andExpect(jsonPath("$.money.confirmedTotal").value(92_000))
        .andExpect(jsonPath("$.money.waiting.availableActions", contains("dispute")));
  }

  @Test
  void 정산이_끝나_닫힌_합의_대기는_미정으로_보이고_기다리는_안과_버튼이_없다() throws Exception {
    // 정산 완료는 기다리던 안만 비우고 상태 칸은 남긴다(ProposalService.closeAllInRoom, decisions 2026-11-29)
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    f.proposed(f.landlord, "p1", split(82_000, 0));
    settle();

    detail(f.tenant)
        .andExpect(jsonPath("$.money.status").value("UNDECIDED"))
        .andExpect(jsonPath("$.money.waiting").value(nullValue()))
        .andExpect(jsonPath("$.money.availableActions", empty()));
  }

  @Test
  void 공유를_그만둔_뒤_상대가_남긴_지불과_바꾼_안은_그만둔_사람에게_보이지_않는다() throws Exception {
    repair = registered();
    payments.confirmed(f.room, repair, f.tenant, f.landlord, 82_000);
    UUID before = proposed(f.landlord, "p1", split(82_000, 0));
    stopSharing(PartySide.TENANT);
    UUID after = proposed(f.landlord, "p2", seen(split(60_000, 22_000), before));
    recordPayment(f.landlord, "m1", 10_000);

    detail(f.tenant)
        .andExpect(jsonPath("$.asOf").value(notNullValue()))
        .andExpect(jsonPath("$.money.status").value("PENDING"))
        .andExpect(jsonPath("$.money.payments", hasSize(1)))
        .andExpect(jsonPath("$.money.confirmedTotal").value(82_000))
        .andExpect(jsonPath("$.money.waiting.proposalId").value(before.toString()))
        .andExpect(jsonPath("$.money.waiting.lines", hasSize(1)))
        // 그만둔 사람은 pipeline이 막고, 보이는 안은 지금 기다리는 안도 아니다
        .andExpect(jsonPath("$.money.waiting.availableActions", empty()))
        .andExpect(jsonPath("$.money.availableActions", empty()));

    // 남은 사람은 자기 행동이 늘 보인다
    detail(f.landlord)
        .andExpect(jsonPath("$.money.payments", hasSize(2)))
        .andExpect(jsonPath("$.money.waiting.proposalId").value(after.toString()));
  }

  @Test
  void 금액이_바뀌어_풀린_이전_합의와_지금_이견의_대상과_사유가_보인다() throws Exception {
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 10_000);
    UUID disputed = f.proposed(f.tenant, "p2", split(46_000, 46_000));
    f.dispute(disputed, f.landlord, "d1", "이 금액에는 동의하기 어려워요").andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.money.status").value("DISPUTE"))
        .andExpect(jsonPath("$.money.agreed").value(nullValue()))
        .andExpect(jsonPath("$.money.previousAgreed.proposalId").value(agreed.toString()))
        .andExpect(jsonPath("$.money.previousAgreed.lines[0].amount").value(82_000))
        .andExpect(jsonPath("$.money.dispute.proposal.proposalId").value(disputed.toString()))
        .andExpect(jsonPath("$.money.dispute.reason").value("이 금액에는 동의하기 어려워요"))
        .andExpect(jsonPath("$.money.dispute.at").value(notNullValue()));
  }

  @Test
  void 합의_뒤_바꾸자는_안에_이견을_남기면_합의와_이견이_함께_보인다() throws Exception {
    // 합의 뒤 새 제안에 이견을 남겨도 합의는 그대로다(03 1-2)
    payments.confirmed(f.room, f.repair, f.tenant, f.landlord, 82_000);
    UUID agreed = f.proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    UUID change = f.proposed(f.tenant, "p2", split(41_000, 41_000));
    f.dispute(change, f.landlord, "d1", "반반은 어려워요").andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.money.status").value("AGREED"))
        .andExpect(jsonPath("$.money.agreed.proposalId").value(agreed.toString()))
        .andExpect(jsonPath("$.money.previousAgreed").value(nullValue()))
        .andExpect(jsonPath("$.money.waiting").value(nullValue()))
        .andExpect(jsonPath("$.money.dispute.proposal.proposalId").value(change.toString()))
        .andExpect(jsonPath("$.money.dispute.reason").value("반반은 어려워요"));
  }

  @Test
  void 공유를_그만둔_뒤_상대가_남긴_이견은_그만둔_사람에게_보이지_않는다() throws Exception {
    repair = registered();
    payments.confirmed(f.room, repair, f.tenant, f.landlord, 82_000);
    UUID before = proposed(f.tenant, "p1", split(82_000, 0));
    stopSharing(PartySide.TENANT);
    f.dispute(before, f.landlord, "d1", "중단 뒤 이견").andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.money.status").value("PENDING"))
        .andExpect(jsonPath("$.money.waiting.proposalId").value(before.toString()))
        .andExpect(jsonPath("$.money.dispute").value(nullValue()));
    detail(f.landlord)
        .andExpect(jsonPath("$.money.status").value("DISPUTE"))
        .andExpect(jsonPath("$.money.dispute.reason").value("중단 뒤 이견"));
  }

  @Test
  void 공유를_그만둔_뒤에도_금액이_바뀌어_풀린_합의는_풀린_채다() throws Exception {
    // 다시 계산이 지불 맞아요도 함께 쌓아(decisions 2026-11-30) 옛 한계(풀린 합의가 합의로 보임)가 없다
    repair = registered();
    payments.confirmed(f.room, repair, f.tenant, f.landlord, 82_000);
    UUID agreed = proposed(f.landlord, "p1", split(82_000, 0));
    f.agree(agreed, f.tenant, "a1").andExpect(status().isOk());
    payments.confirmed(f.room, repair, f.tenant, f.landlord, 10_000);
    stopSharing(PartySide.TENANT);

    detail(f.tenant)
        .andExpect(jsonPath("$.asOf").value(notNullValue()))
        .andExpect(jsonPath("$.money.status").value("UNDECIDED"))
        .andExpect(jsonPath("$.money.confirmedTotal").value(92_000))
        .andExpect(jsonPath("$.money.agreed").value(nullValue()))
        .andExpect(jsonPath("$.money.previousAgreed.proposalId").value(agreed.toString()));
  }

  @Test
  void 공유를_그만둔_뒤_상대가_단_맞아요는_그만둔_사람에게_확인_전으로_보인다() throws Exception {
    repair = registered();
    UUID payment = recordPayment(f.tenant, "m1", 30_000);
    stopSharing(PartySide.TENANT);
    respondAck(payment, f.landlord, "r1").andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.money.payments[0].response").value("PENDING"))
        .andExpect(jsonPath("$.money.payments[0].confirmedAmount").value(nullValue()))
        .andExpect(jsonPath("$.money.confirmedTotal").value(0));
    detail(f.landlord)
        .andExpect(jsonPath("$.money.payments[0].response").value("ACK"))
        .andExpect(jsonPath("$.money.payments[0].confirmedAmount").value(30_000))
        .andExpect(jsonPath("$.money.confirmedTotal").value(30_000));
  }

  @Test
  void 공유_중단_전에_보충한_지불은_다시_확인하기_전까지_PENDING으로_보인다() throws Exception {
    repair = registered();
    UUID payment = recordPayment(f.tenant, "m1", 82_000);
    mvc.perform(
            post("/api/payments/{id}/respond", payment)
                .with(loginAs(f.landlord))
                .header("Idempotency-Key", "r1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"answer":"NEED_MORE","reason":"영수증을 더 보여 주세요","seenVersionNo":1}
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("NEED_MORE"));
    mvc.perform(
            post("/api/payments/{id}/supplement", payment)
                .with(loginAs(f.tenant))
                .header("Idempotency-Key", "s1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"description":"영수증 내역을 덧붙였어요"}
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("PENDING"));

    stopSharing(PartySide.LANDLORD);

    detail(f.landlord)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.asOf").value(notNullValue()))
        .andExpect(jsonPath("$.money.payments[0].id").value(payment.toString()))
        .andExpect(jsonPath("$.money.payments[0].response").value("PENDING"))
        .andExpect(jsonPath("$.money.payments[0].responseReason").value(nullValue()))
        .andExpect(jsonPath("$.money.payments[0].confirmedAmount").value(nullValue()))
        // 그만두기 전의 보류와 보충은 보이므로 도장과 다음 시각도 지금과 같다
        .andExpect(jsonPath("$.money.payments[0].stamped").value(true))
        .andExpect(jsonPath("$.money.payments[0].nextRerequestAt").value(notNullValue()))
        // 그만두기 전의 보충 설명도 보인다(#728)
        .andExpect(jsonPath("$.money.payments[0].supplements.length()").value(1))
        .andExpect(jsonPath("$.money.payments[0].supplements[0].side").value("TENANT"))
        .andExpect(
            jsonPath("$.money.payments[0].supplements[0].description").value("영수증 내역을 덧붙였어요"))
        .andExpect(jsonPath("$.money.pendingTotal").value(82_000))
        .andExpect(jsonPath("$.money.confirmedTotal").value(0));
  }

  @Test
  void MONEY_2b_보충_뒤_PENDING이어도_도장은_남고_다음_요청_시각은_보충부터_7일_뒤다() throws Exception {
    UUID payment = recordPayment(f.tenant, "m1", 82_000);
    detail(f.tenant)
        .andExpect(jsonPath("$.money.payments[0].stamped").value(false))
        .andExpect(jsonPath("$.money.payments[0].nextRerequestAt").value(nullValue()));

    respond(payment, f.landlord, "r1", "NEED_MORE").andExpect(status().isOk());
    detail(f.tenant)
        .andExpect(jsonPath("$.money.payments[0].stamped").value(true))
        .andExpect(jsonPath("$.money.payments[0].nextRerequestAt").value(nullValue()));

    Instant before = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    supplement(payment, f.tenant, "s1").andExpect(status().isOk());
    Instant after = Instant.now();

    String body =
        detail(f.tenant)
            .andExpect(jsonPath("$.money.payments[0].response").value("PENDING"))
            .andExpect(jsonPath("$.money.payments[0].stamped").value(true))
            .andReturn()
            .getResponse()
            .getContentAsString();
    Instant next = Instant.parse(JsonPath.read(body, "$.money.payments[0].nextRerequestAt"));
    assertThat(next).isBetween(before.plus(Duration.ofDays(7)), after.plus(Duration.ofDays(7)));
    // 상대에게도 같은 시각이 보인다(하자 Defect.nextRerequestAt과 같은 모양)
    detail(f.landlord)
        .andExpect(jsonPath("$.money.payments[0].stamped").value(true))
        .andExpect(jsonPath("$.money.payments[0].nextRerequestAt").value(next.toString()))
        // 확인하는 쪽이 보충 설명을 본다(#728)
        .andExpect(
            jsonPath("$.money.payments[0].supplements[0].description").value("영수증 내역을 덧붙였어요"));
  }

  @Test
  void 공유를_그만둔_뒤_상대가_남긴_보류는_그만둔_사람에게_도장_전으로_보인다() throws Exception {
    repair = registered();
    UUID payment = recordPayment(f.tenant, "m1", 30_000);
    stopSharing(PartySide.TENANT);
    respond(payment, f.landlord, "r1", "NEED_MORE").andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.asOf").value(notNullValue()))
        .andExpect(jsonPath("$.money.payments[0].response").value("PENDING"))
        .andExpect(jsonPath("$.money.payments[0].stamped").value(false));
    detail(f.landlord).andExpect(jsonPath("$.money.payments[0].stamped").value(true));
  }

  @Test
  void 받는_사람이_상대_당사자인_지불은_확인돼도_확인된_합에_넣지_않는다() throws Exception {
    UUID payment =
        idOf(
            mvc.perform(
                    post("/api/repair-cases/{id}/payments", repair)
                        .with(loginAs(f.tenant))
                        .header("Idempotency-Key", "m1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                            "{\"payer\":{\"kind\":\"TENANT\"},\"payee\":{\"kind\":\"COUNTERPART\"},"
                                + "\"amount\":5000,\"paidOn\":\"2026-11-28\","
                                + "\"similarConfirmed\":true}"))
                .andExpect(status().isCreated())
                .andReturn());
    respondAck(payment, f.landlord, "r1").andExpect(status().isOk());

    detail(f.tenant)
        .andExpect(jsonPath("$.money.pendingTotal").value(0))
        .andExpect(jsonPath("$.money.payments[0].payee.kind").value("COUNTERPART"))
        .andExpect(jsonPath("$.money.payments[0].confirmedAmount").value(5_000))
        .andExpect(jsonPath("$.money.confirmedTotal").value(0));
  }

  private ResultActions detail(UUID memberId) throws Exception {
    return mvc.perform(get("/api/repair-cases/{id}", repair).with(loginAs(memberId)));
  }

  private UUID proposed(UUID memberId, String key, String body) throws Exception {
    return idOf(
        mvc.perform(
                post("/api/repair-cases/{id}/proposals", repair)
                    .with(loginAs(memberId))
                    .header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isCreated())
            .andReturn());
  }

  /** 세입자가 API로 하자를 등록한 수리 건(등록 행동이 남아 공유 중단 뒤 다시 계산할 수 있다). */
  private UUID registered() throws Exception {
    UUID part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        part,
        f.room);
    return idOf(
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", f.room)
                    .with(loginAs(f.tenant))
                    .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + part
                            + "\",\"title\":\"천장 누수\",\"description\":\"비 오면 물이 떨어져요\","
                            + "\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn());
  }

  private UUID recordPayment(UUID memberId, String key, long amount) throws Exception {
    String payer = memberId.equals(f.tenant) ? "TENANT" : "LANDLORD";
    return idOf(
        mvc.perform(
                post("/api/repair-cases/{id}/payments", repair)
                    .with(loginAs(memberId))
                    .header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"payer\":{\"kind\":\""
                            + payer
                            + "\"},\"payee\":{\"kind\":\"VENDOR\"},\"amount\":"
                            + amount
                            + ",\"paidOn\":\"2026-11-28\",\"similarConfirmed\":true}"))
            .andExpect(status().isCreated())
            .andReturn());
  }

  private ResultActions respondAck(UUID payment, UUID memberId, String key) throws Exception {
    return mvc.perform(
        post("/api/payments/{id}/respond", payment)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"answer\":\"ACK\",\"seenVersionNo\":1}"));
  }

  /** 첫 판에 보류·이견으로 답한다(사유 필요). */
  private ResultActions respond(UUID payment, UUID memberId, String key, String answer)
      throws Exception {
    return mvc.perform(
        post("/api/payments/{id}/respond", payment)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"answer\":\""
                    + answer
                    + "\",\"reason\":\"영수증을 더 보여 주세요\",\"seenVersionNo\":1}"));
  }

  private ResultActions supplement(UUID payment, UUID memberId, String key) throws Exception {
    return mvc.perform(
        post("/api/payments/{id}/supplement", payment)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"description\":\"영수증 내역을 덧붙였어요\"}"));
  }

  /** 정산을 마친 호실로 만든다: 호실 단계를 정산 완료로 두고, 정산 완료가 하듯 기다리던 수리비 안만 비운다(상태 칸은 그대로). */
  private void settle() {
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        f.room);
    jdbc.update(
        "UPDATE state.repair_case SET current_proposal_id = NULL WHERE room_record_id = ?", f.room);
  }

  /** 앱 시계로 지금을 공유 중단 시각으로 남긴다(DB 컨테이너 시계와 어긋나지 않게). */
  private void stopSharing(PartySide side) {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = ?",
        Timestamp.from(Instant.now()),
        f.room,
        side.name());
  }
}
