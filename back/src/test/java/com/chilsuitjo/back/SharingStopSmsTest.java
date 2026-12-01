package com.chilsuitjo.back;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.repository.FakeSmsGateway;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.rule.NoticeResendState;
import com.chilsuitjo.back.notification.service.NoticeResendEligibility;
import com.chilsuitjo.back.notification.service.OutboxWorker;
import com.chilsuitjo.back.room.service.SharingService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 공유 그만두기(#698 CONS-3) 뒤 D 쪽 문자가 안전한지 실제 작업자로 본다: 닫힌 요청의 대기 문자는 보내기 직전 취소(#685), 닫힌 요청의 실패 문자는 다시
 * 보내기 대상이 아님(NOTI-6b), 그만둬도 열린 거주 종료 요청의 문자는 취소하지 않음(#370 Q4).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {"test.notification.wait-service=jpa", "app.outbox.worker.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SharingStopSmsTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private SharingService sharing;
  @Autowired private OutboxWorker worker;
  @Autowired private FakeSmsGateway gateway;
  @Autowired private NoticeRepository notices;
  @Autowired private NoticeResendEligibility resend;
  @Autowired private PlatformTransactionManager transactionManager;

  private UUID room;
  private UUID tenant;
  private UUID landlord;
  private UUID part;

  @BeforeEach
  void setUp() {
    gateway.reset();
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '그만두기 문자 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    tenant = member();
    landlord = member();
    connected(PartySide.TENANT, tenant);
    connected(PartySide.LANDLORD, landlord);
    part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        part,
        room);
  }

  @Test
  void 그만두면_닫힌_요청의_대기_문자는_보내지_않고_실패_문자는_다시_보낼_수_없다() throws Exception {
    register();
    List<UUID> pending = smsNotices("REQUESTED");
    // 하자 확인 요청 문자(실패로 만들 것)와 아직 안 나간 다른 문자가 함께 있어야 둘 다 본다
    act("start");
    act("request-close");
    pending = smsNotices("REQUESTED");
    assertThat(pending).hasSizeGreaterThan(1);
    UUID failed = pending.getFirst();
    fail(failed);
    assertThat(resendBlock(failed)).isEqualTo(NoticeResendState.Block.NONE);

    sharing.stop(room, landlord, "stop-" + UUID.randomUUID());
    drain();

    for (UUID id : pending.subList(1, pending.size())) {
      assertThat(noticeStatus(id)).as("대기 문자 %s", id).isEqualTo("CANCELLED");
      assertThat(gateway.sentBatchIds()).doesNotContain(id);
    }
    assertThat(resendBlock(failed)).isEqualTo(NoticeResendState.Block.NOT_NOW);
  }

  @Test
  void 그만둬도_열린_거주_종료_요청의_문자는_취소하지_않는다() throws Exception {
    mvc.perform(
            post("/api/rooms/{id}/move-out", room)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "move-" + UUID.randomUUID()))
        .andExpect(status().isOk());
    List<UUID> end = smsNotices("REQUESTED");
    assertThat(end).isNotEmpty();

    sharing.stop(room, tenant, "stop-" + UUID.randomUUID());
    drain();

    for (UUID id : end) {
      assertThat(noticeStatus(id)).isNotEqualTo("CANCELLED");
    }
  }

  private NoticeResendState.Block resendBlock(UUID noticeId) {
    return new TransactionTemplate(transactionManager)
        .execute(status -> {
          Notice notice = notices.findById(noticeId).orElseThrow();
          return resend.check(notice);
        });
  }

  /** 업체가 거절해 최종 실패한 문자처럼 만든다(줄은 끝남). */
  private void fail(UUID noticeId) {
    jdbc.update(
        """
        UPDATE state.notice SET status = 'FAILED', sent_at = now() - interval '1 hour',
          provider_message_id = 'fake-' || id, batch_lead_id = id,
          delivery_check_due_at = now() + interval '2 days', failed_at = now()
        WHERE id = ?
        """,
        noticeId);
    jdbc.update("UPDATE state.outbox SET status = 'DONE' WHERE dedupe_key = ?", "sms:" + noticeId);
  }

  private void drain() {
    for (int i = 0;
        i < 20
            && jdbc.queryForObject(
                    "SELECT count(*) FROM state.outbox o JOIN state.notice n"
                        + " ON o.dedupe_key = 'sms:' || n.id"
                        + " WHERE n.room_record_id = ? AND o.status = 'PENDING'",
                    Integer.class,
                    room)
                > 0;
        i++) {
      worker.runOnce();
    }
  }

  private List<UUID> smsNotices(String status) {
    return jdbc.queryForList(
        "SELECT id FROM state.notice WHERE room_record_id = ? AND channel = 'SMS' AND status = ?"
            + " ORDER BY created_at, id",
        UUID.class,
        room,
        status);
  }

  private String noticeStatus(UUID id) {
    return jdbc.queryForObject("SELECT status FROM state.notice WHERE id = ?", String.class, id);
  }

  private void act(String action) throws Exception {
    UUID caseId =
        jdbc.queryForObject(
            "SELECT id FROM state.repair_case WHERE room_record_id = ?", UUID.class, room);
    mvc.perform(
            post("/api/repair-cases/{id}/" + action, caseId)
                .with(loginAs(tenant))
                .header("Idempotency-Key", action + "-" + UUID.randomUUID()))
        .andExpect(status().isOk());
  }

  private void register() throws Exception {
    mvc.perform(
            post("/api/rooms/{id}/repair-cases", room)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "reg-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"roomPartId\":\""
                        + part
                        + "\",\"title\":\"천장 누수\",\"description\":\"비 오면 물이 떨어져요\","
                        + "\"uploadTickets\":[\""
                        + UUID.randomUUID()
                        + "\"]}"))
        .andExpect(status().isCreated());
  }

  /** 인증된 번호가 있고 문자를 켠 회원(실제 번호 조회가 VerifiedMember로 판정). */
  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, phone, phone_verified_at, created_at, version)"
            + " VALUES (?, 'ACTIVE', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
        id,
        "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000)));
    return id;
  }

  private void connected(PartySide side, UUID memberId) {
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
}
