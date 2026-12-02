package com.chilsuitjo.back.action.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionChainVerifier.Result;
import com.chilsuitjo.back.global.common.PartySide;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴 부분 삭제(V37 {@code purge_withdrawal_draft}) 뒤에도 행동 체인이 이어지는지(#775 B 요청, #760, 05 2-10 「해시 체인」
 * 41·42·43 예). 진짜 {@code JpaActionWriter}로 쓴 체인에서 초안의 중간 행동과 마지막 행동을 함수로 지운 뒤 검증하고, 다음 행동이 {@code
 * last_seq + 1}과 지운 행동의 해시로 이어지는지 본다. 검증은 {@code --verify-chain}과 같은 {@link
 * ActionChainVerifier#verify}로 한다(명령 자체의 입출력은 {@code ActionChainVerifyCommandTest}).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties =
        "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public")
@Transactional
@ActiveProfiles("test")
class WithdrawalDraftPurgeChainTest {

  @Autowired private ActionWriter writer;
  @Autowired private JdbcTemplate jdbc;
  @PersistenceContext private EntityManager entityManager;

  private final Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);
  private final Actor tenant = Actor.member(UUID.randomUUID()).withSide(PartySide.TENANT);
  private final Actor landlord = Actor.member(UUID.randomUUID()).withSide(PartySide.LANDLORD);
  private UUID room;
  private ActionChainVerifier verifier;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record (id, region_code, alias, status, created_by_side,
          counterpart_first_connected_at, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP,
          CURRENT_TIMESTAMP, 0)
        """,
        room);
    for (Actor member : List.of(tenant, landlord)) {
      jdbc.update(
          "INSERT INTO member (id, status, created_at, version)"
              + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
          member.memberId());
    }
    party("TENANT", null, "WITHDRAWN");
    party("LANDLORD", landlord.memberId(), "CONNECTED");
    verifier = new ActionChainVerifier(jdbc, List.of(), 2);
  }

  @Test
  void 초안의_중간_행동과_마지막_행동을_지워도_체인이_맞고_다음_행동이_이어진다() {
    UUID draft = repairCase(null);
    UUID shown = repairCase(at);
    write(tenant, ActionType.CREATE_ROOM, "k1", null, 1);
    ActionEntry middle = write(tenant, ActionType.REGISTER, "k2", draft, 2);
    write(tenant, ActionType.REGISTER, "k3", shown, 3);
    ActionEntry last = write(tenant, ActionType.CORRECT, "k4", draft, 4);
    byte[] lastHash = hashOf(last.roomSeq());
    entityManager.flush();
    entityManager.clear();

    jdbc.execute("SET LOCAL app.purge = 'off'");
    assertThat(
            jdbc.queryForObject(
                "SELECT purge_withdrawal_draft(?, 'REPAIR_CASE', ?, CURRENT_TIMESTAMP)",
                String.class,
                room,
                draft))
        .isEqualTo("DELETED");

    assertThat(
            jdbc.queryForList(
                "SELECT room_seq FROM deletion_log WHERE chain_room_id = ? ORDER BY room_seq",
                Long.class,
                room))
        .containsExactly(middle.roomSeq(), last.roomSeq());
    Result afterPurge = verifier.verify(room);
    assertThat(afterPurge.ok()).as("%s", afterPurge).isTrue();
    assertThat(afterPurge.checked()).isEqualTo(4);

    ActionEntry next = write(landlord, ActionType.RESPOND_DEFECT, "k5", shown, 5);
    entityManager.flush();

    assertThat(next.roomSeq()).isEqualTo(last.roomSeq() + 1);
    assertThat(
            jdbc.queryForObject(
                "SELECT prev_hash FROM action WHERE id = ?", byte[].class, next.id()))
        .isEqualTo(lastHash);
    Result afterNext = verifier.verify(room);
    assertThat(afterNext.ok()).as("%s", afterNext).isTrue();
    assertThat(afterNext.checked()).isEqualTo(5);
  }

  /**
   * ②(V43 {@code purge_withdrawal_stopped}): 자기 공유 중단 뒤에 보인 수리 건에 남긴 중간·마지막 행동을 지워도 체인이 맞고 다음 행동이
   * 이어진다.
   */
  @Test
  void 공유_중단_뒤_남긴_중간_행동과_마지막_행동을_지워도_체인이_맞고_다음_행동이_이어진다() {
    UUID shown = repairCase(at);
    jdbc.update(
        "UPDATE party SET sharing_stopped_at = ? WHERE room_record_id = ? AND side = 'TENANT'",
        java.sql.Timestamp.from(at.plusSeconds(2)),
        room);
    write(tenant, ActionType.CREATE_ROOM, "s1", null, 1);
    ActionEntry note = write(tenant, ActionType.NOTE_PROGRESS, "s2", shown, 3);
    jdbc.update(
        "INSERT INTO progress_note (id, room_record_id, repair_case_id, side, text, created_at)"
            + " VALUES (gen_random_uuid(), ?, ?, 'TENANT', '부품 기다리는 중', ?)",
        room,
        shown,
        java.sql.Timestamp.from(at.plusSeconds(3)));
    write(landlord, ActionType.RESPOND_DEFECT, "s3", shown, 4);
    ActionEntry last = write(tenant, ActionType.ADD_PHOTO, "s4", shown, 5);
    byte[] lastHash = hashOf(last.roomSeq());
    entityManager.flush();
    entityManager.clear();

    jdbc.execute("SET LOCAL app.purge = 'off'");
    for (ActionEntry entry : List.of(note, last)) {
      assertThat(
              jdbc.queryForObject(
                  "SELECT purge_withdrawal_stopped(?, ?, CURRENT_TIMESTAMP)",
                  String.class,
                  room,
                  entry.id()))
          .isEqualTo("DELETED");
    }

    Result afterPurge = verifier.verify(room);
    assertThat(afterPurge.ok()).as("%s", afterPurge).isTrue();
    assertThat(afterPurge.checked()).isEqualTo(4);
    ActionEntry next = write(landlord, ActionType.RESPOND_DEFECT, "s5", shown, 6);
    entityManager.flush();
    assertThat(next.roomSeq()).isEqualTo(last.roomSeq() + 1);
    assertThat(
            jdbc.queryForObject(
                "SELECT prev_hash FROM action WHERE id = ?", byte[].class, next.id()))
        .isEqualTo(lastHash);
    assertThat(verifier.verify(room).ok()).isTrue();
  }

  private ActionEntry write(Actor actor, ActionType type, String key, UUID repair, int second) {
    ActionTarget target = repair == null ? null : ActionTarget.repairCase(repair);
    return writer.write(
        new ActionCommand(room, actor, type, key, target, null, null, null, null),
        UUID.randomUUID(),
        at.plusSeconds(second));
  }

  private byte[] hashOf(long seq) {
    entityManager.flush();
    return jdbc.queryForObject(
        "SELECT hash FROM action WHERE room_record_id = ? AND room_seq = ?",
        byte[].class,
        room,
        seq);
  }

  private void party(String side, UUID member, String status) {
    jdbc.update(
        "INSERT INTO party (id, room_record_id, side, member_id, status, created_at, version)"
            + " VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)",
        UUID.randomUUID(),
        room,
        side,
        member,
        status);
  }

  /** 세입자가 등록한 수리 건. {@code shownAt}이 null이면 상대에게 보인 적 없는 초안. */
  private UUID repairCase(Instant shownAt) {
    UUID id = UUID.randomUUID();
    UUID content = UUID.randomUUID();
    UUID part = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO room_part (id, room_record_id, zone, name, sort_order, created_at, version)"
            + " VALUES (?, ?, '안방', '천장', 0, CURRENT_TIMESTAMP, 0)",
        part,
        room);
    jdbc.update(
        """
        INSERT INTO repair_case (id, room_record_id, current_content_id, status, defect_ack,
          money_status, created_by_side, first_shown_at, created_at, version)
        VALUES (?, ?, ?, 'NOT_STARTED', 'PENDING', 'UNDECIDED', 'TENANT', ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        content,
        shownAt == null ? null : java.sql.Timestamp.from(shownAt));
    jdbc.update(
        """
        INSERT INTO repair_content (id, room_record_id, repair_case_id, no, room_part_id, title,
          created_by_side, created_at)
        VALUES (?, ?, ?, 1, ?, '누수', 'TENANT', CURRENT_TIMESTAMP)
        """,
        content,
        room,
        id,
        part);
    return id;
  }
}
