package com.chilsuitjo.back.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.Uuids;
import com.chilsuitjo.back.payment.dto.PayeeRequest;
import com.chilsuitjo.back.payment.dto.PayerRequest;
import com.chilsuitjo.back.payment.dto.PaymentCreateRequest;
import com.chilsuitjo.back.payment.entity.Payment;
import com.chilsuitjo.back.payment.entity.PaymentVersion;
import com.chilsuitjo.back.payment.repository.PaymentRepository;
import com.chilsuitjo.back.payment.repository.PaymentVersionRepository;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.proposal.MoneyAgendaFixture;
import com.chilsuitjo.back.room.service.RoomAccessService;
import com.chilsuitjo.back.room.service.ShownOnWithdrawal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 지불의 공개 시각({@code first_shown_at}, 05 2-10, #471)을 진짜 DB와 pipeline으로 본다. 만들 때는 상대가 지금 보는 지불만 채우고,
 * 연결 전·상대 공유 중단 중에 남긴 지불은 비워 둔다. 탈퇴 때는 {@link PaymentShownOnWithdrawal}이 탈퇴자가 남긴 빈 지불을 채운다(탈퇴 흐름은
 * 상대가 지금 공유를 그만둔 호실에서만 부름).
 *
 * <p>pipeline이 바깥 트랜잭션을 거절해서 {@code @Transactional}로 되돌리지 않는다. 테스트마다 새 호실을 만든다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentFirstShownAtTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private PaymentService payments;
  @Autowired private RoomAccessService access;
  @Autowired private PaymentShownOnWithdrawal service;
  @Autowired private List<ShownOnWithdrawal> all;
  @Autowired private PaymentRepository paymentRows;
  @Autowired private PaymentVersionRepository versionRows;

  private MoneyAgendaFixture f;

  @BeforeEach
  void setUp() {
    f = new MoneyAgendaFixture(mvc, jdbc, transactionManager);
  }

  @Test
  void 탈퇴_흐름이_부르는_구현으로_등록된다() {
    assertThat(all).contains(service);
  }

  @Test
  void 연결된_상대에게_남긴_지불은_만든_시각이_공개_시각이다() {
    UUID payment = record(f.tenant, 30_000);

    assertThat(firstShownAt(payment)).isEqualTo(createdAt(payment));
  }

  @Test
  void 연결_전_상대에게_남긴_지불은_비워_둔다() {
    jdbc.update(
        "UPDATE state.party SET status = 'INVITED', member_id = NULL, connected_at = NULL"
            + " WHERE room_record_id = ? AND side = 'LANDLORD'",
        f.room);

    UUID payment = record(f.tenant, 30_000);

    assertThat(firstShownAt(payment)).isNull();
  }

  @Test
  void 상대가_그만둔_동안_남긴_지불은_비워_두고_탈퇴_때_탈퇴_시각으로_채운다() {
    UUID before = record(f.tenant, 30_000);
    Instant shownBefore = firstShownAt(before);
    stopSharing(PartySide.LANDLORD);
    UUID during = record(f.tenant, 40_000);
    assertThat(firstShownAt(during)).isNull();
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);

    mark(PartySide.TENANT, at);

    assertThat(firstShownAt(during)).isEqualTo(at);
    // 이미 보인 지불은 처음 시각 그대로다
    assertThat(firstShownAt(before)).isEqualTo(shownBefore);
  }

  @Test
  void 탈퇴하는_측이_남긴_지불만_채운다() {
    stopSharing(PartySide.LANDLORD);
    UUID tenantPayment = record(f.tenant, 40_000);
    // 그만둔 사람이 그 전에 남겼는데 비어 있는 지불(애매하면 남긴다와 상관없이 다른 측 것)
    UUID landlordPayment = insertedNotShown(PartySide.LANDLORD);
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);

    mark(PartySide.TENANT, at);

    assertThat(firstShownAt(tenantPayment)).isEqualTo(at);
    assertThat(firstShownAt(landlordPayment)).isNull();
  }

  @Test
  void 탈퇴자_자신이_그만둔_뒤에_남긴_지불은_채우지_않는다() {
    // 탈퇴자가 그만둔 뒤에는 pipeline이 지불을 막으므로 그 시각 뒤에 만든 행을 바로 넣는다
    stopSharing(PartySide.LANDLORD);
    stopSharing(PartySide.TENANT);
    UUID afterOwnStop = insertedNotShown(PartySide.TENANT);
    Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);

    mark(PartySide.TENANT, at);

    assertThat(firstShownAt(afterOwnStop)).isNull();
  }

  @Test
  void 탈퇴_트랜잭션_밖에서_부르면_거절한다() {
    assertThatThrownBy(
            () -> service.markShownOnWithdrawal(f.room, PartySide.TENANT, null, Instant.now()))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  // ---- 준비물 ----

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

  /** pipeline 없이 비어 있는 지불 머리와 첫 판(기록한 측 지정)을 지금 시각으로 넣는다. */
  private UUID insertedNotShown(PartySide side) {
    UUID id = Uuids.v7();
    UUID versionId = Uuids.v7();
    Instant now = Instant.now();
    // 머리와 첫 판은 서로를 가리켜(지연 FK) 한 트랜잭션에 넣어야 커밋 때 검사를 지난다
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(tx -> {
          paymentRows.saveAndFlush(new Payment(id, f.room, f.repair, versionId, false, now));
          versionRows.saveAndFlush(
              new PaymentVersion(
                  versionId,
                  f.room,
                  id,
                  1,
                  PayerKind.valueOf(side.name()),
                  null,
                  PayeeKind.VENDOR,
                  null,
                  10_000,
                  LocalDate.of(2026, 11, 27),
                  side,
                  null,
                  null,
                  now));
        });
    return id;
  }

  /** 탈퇴 흐름처럼 탈퇴하는 측의 지금 공유 중단 시각을 함께 넘겨 트랜잭션 안에서 부른다. */
  private void mark(PartySide withdrawer, Instant at) {
    Timestamp stopped =
        jdbc.queryForObject(
            "SELECT sharing_stopped_at FROM state.party WHERE room_record_id = ? AND side = ?",
            Timestamp.class,
            f.room,
            withdrawer.name());
    Instant withdrawerStoppedAt = stopped == null ? null : stopped.toInstant();
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> service.markShownOnWithdrawal(f.room, withdrawer, withdrawerStoppedAt, at));
  }

  /** 이 측이 지금 공유를 그만둔다(연결된 회원 그대로, 03 B). */
  private void stopSharing(PartySide side) {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = clock_timestamp()"
            + " WHERE room_record_id = ? AND side = ?",
        f.room,
        side.name());
  }

  private Instant firstShownAt(UUID payment) {
    Timestamp at =
        jdbc.queryForObject(
            "SELECT first_shown_at FROM state.payment WHERE id = ?", Timestamp.class, payment);
    return at == null ? null : at.toInstant();
  }

  private Instant createdAt(UUID payment) {
    return jdbc.queryForObject(
            "SELECT created_at FROM state.payment WHERE id = ?", Timestamp.class, payment)
        .toInstant();
  }
}
