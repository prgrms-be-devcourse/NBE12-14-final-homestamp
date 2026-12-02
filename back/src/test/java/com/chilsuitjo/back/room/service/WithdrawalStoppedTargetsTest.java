package com.chilsuitjo.back.room.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.room.rule.WithdrawalFate;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴 저장이 부분 삭제 ② 대상을 목록에 넣는다(#775 4번, {@link RoomWithdrawalService#addPurgeTargets}). 고르는 것은 #314
 * {@code WithdrawalUnseen}의 {@code partialItems}·{@code livingConfirmations}이다. 공유를 그만둔 호실의 탈퇴는 아직
 * #432 임시 막음으로 거절되어 {@code leave}를 거치지 않고 목록 넣기를 바로 부른다(막음은 #314가 지움).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties =
        "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public")
@Transactional
@ActiveProfiles("test")
class WithdrawalStoppedTargetsTest {

  private static final Instant STOPPED = Instant.parse("2026-11-20T00:00:00Z");
  private static final Instant AT = Instant.parse("2026-11-25T00:00:00Z");

  @Autowired private RoomWithdrawalService service;
  @Autowired private JdbcTemplate jdbc;

  private final AtomicLong seq = new AtomicLong();
  private final UUID member = UUID.randomUUID();
  private UUID room;
  private UUID shownCase;

  @BeforeEach
  void connectedRoom() {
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
    shownCase = repairCase(STOPPED.minusSeconds(3600));
  }

  @Test
  void listsProgressNotesPhotosAndLivingConfirmationsLeftAfterOwnStop() {
    UUID note = action("NOTE_PROGRESS", "TENANT", STOPPED.plusSeconds(10), shownCase, null);
    UUID added = action("ADD_PHOTO", "TENANT", STOPPED.plusSeconds(20), shownCase, photo());
    UUID living = action("CONFIRM_LIVING", "TENANT", STOPPED.plusSeconds(30), null, null);
    // 그만두기 전·같은 시각, 상대 측 행동은 넣지 않는다
    action("ADD_PHOTO", "TENANT", STOPPED, shownCase, photo());
    action("NOTE_PROGRESS", "TENANT", STOPPED.minusSeconds(10), shownCase, null);
    action("RESPOND_DEFECT", "LANDLORD", STOPPED.plusSeconds(40), shownCase, null);

    service.addPurgeTargets(member, room, WithdrawalFate.SHARED, PartySide.TENANT, STOPPED, AT);

    assertThat(actionTargets()).containsExactlyInAnyOrder(note, added, living);
  }

  /** 지운 사진(누가 지웠든)이 붙은 행동은 남기므로 넣지 않는다(#314 규칙 keptItems, V43 KEPT_REFERENCED와 같음). */
  @Test
  void skipsActionWithErasedPhoto() {
    UUID photo = photo();
    action("ADD_PHOTO", "TENANT", STOPPED.plusSeconds(10), shownCase, photo);
    eraseAction(photo);

    service.addPurgeTargets(member, room, WithdrawalFate.SHARED, PartySide.TENANT, STOPPED, AT);

    assertThat(actionTargets()).isEmpty();
  }

  /** ① 대상 수리 건(보인 적 없는 탈퇴자 건)에 남긴 행동은 ②로 넣지 않고 건 하나로 넣는다(①이 건째로 지우거나 남김). */
  @Test
  void leavesDraftCaseActionsToTheDraftTarget() {
    UUID draft = repairCase(null);
    action("NOTE_PROGRESS", "TENANT", STOPPED.plusSeconds(10), draft, null);

    service.addPurgeTargets(member, room, WithdrawalFate.SHARED, PartySide.TENANT, STOPPED, AT);

    assertThat(actionTargets()).isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT target_id FROM withdrawal_purge_target WHERE member_id = ?"
                    + " AND target_kind = 'REPAIR_CASE'",
                UUID.class,
                member))
        .containsExactly(draft);
  }

  /**
   * 연결 전에 상대가 만든 수리 건(공개 시각이 비어 있음)은 ① 대상이 아니라, 탈퇴자가 자기 공유 중단 뒤 그 건에 남긴 진행 상황·사진 추가는 ② 대상으로 넣는다(C
   * 6143801504 회귀 시험).
   */
  @Test
  void listsActionsOnCounterpartsCaseWhoseShownTimeIsEmpty() {
    UUID landlordCase = repairCase(null);
    jdbc.update("UPDATE repair_case SET created_by_side = 'LANDLORD' WHERE id = ?", landlordCase);
    UUID note = action("NOTE_PROGRESS", "TENANT", STOPPED.plusSeconds(10), landlordCase, null);
    UUID added = action("ADD_PHOTO", "TENANT", STOPPED.plusSeconds(20), landlordCase, photo());

    service.addPurgeTargets(member, room, WithdrawalFate.SHARED, PartySide.TENANT, STOPPED, AT);

    assertThat(actionTargets()).containsExactlyInAnyOrder(note, added);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM withdrawal_purge_target WHERE member_id = ?"
                    + " AND target_kind = 'REPAIR_CASE'",
                Integer.class,
                member))
        .isZero();
  }

  /** 탈퇴자가 공유 중이면 ② 대상이 없다. */
  @Test
  void listsNoActionWhenWithdrawerWasSharing() {
    action("NOTE_PROGRESS", "TENANT", STOPPED.plusSeconds(10), shownCase, null);

    service.addPurgeTargets(member, room, WithdrawalFate.SHARED, PartySide.TENANT, null, AT);

    assertThat(actionTargets()).isEmpty();
  }

  private java.util.List<UUID> actionTargets() {
    return jdbc.queryForList(
        "SELECT target_id FROM withdrawal_purge_target WHERE member_id = ? AND room_record_id = ?"
            + " AND target_kind = 'ACTION' AND withdrawn_at = ?",
        UUID.class,
        member,
        room,
        Timestamp.from(AT));
  }

  /** 세입자가 등록한 수리 건. {@code shownAt}이 null이면 보인 적 없는 초안(① 대상). */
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
        shownAt == null ? null : Timestamp.from(shownAt));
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

  private UUID photo() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO photo (id, room_record_id, repair_case_id, stage, uploaded_by_side,"
            + " original_key, thumb_key, original_sha256, thumb_sha256, size_bytes, created_at)"
            + " VALUES (?, ?, ?, 'PROGRESS', 'TENANT', ?, ?, ?, ?, 1, CURRENT_TIMESTAMP)",
        id,
        room,
        shownCase,
        "photos/" + id + "/original.jpg",
        "photos/" + id + "/thumb.jpg",
        "0".repeat(64),
        "0".repeat(64));
    return id;
  }

  private void eraseAction(UUID photo) {
    insertAction("ERASE_PHOTO", "TENANT", STOPPED.plusSeconds(50), "photo_id", photo, "{}");
  }

  /** 행동 하나. 사진이 있으면 payload {@code photos}에 넣는다({@code ActionPhotos.attached}). */
  private UUID action(String type, String side, Instant at, UUID repairCase, UUID photo) {
    String payload =
        photo == null
            ? "{}"
            : "{\"photos\": [{\"photoId\": \""
                + photo
                + "\", \"originalSha256\": \""
                + "0".repeat(64)
                + "\", \"sortOrder\": 0}]}";
    return insertAction(type, side, at, "repair_case_id", repairCase, payload);
  }

  private UUID insertAction(
      String type, String side, Instant at, String column, UUID target, String payload) {
    UUID id = UUID.randomUUID();
    long next = seq.incrementAndGet();
    byte[] prev = new byte[32];
    byte[] hash = new byte[32];
    prev[0] = (byte) (next - 1);
    hash[0] = (byte) next;
    jdbc.update(
        "INSERT INTO action (id, room_record_id, room_seq, prev_hash, hash, actor_side, actor_key,"
            + " type, idempotency_key, request_id, hash_version, created_at, "
            + column
            + ", payload) VALUES (?, ?, ?, ?, ?, ?, 'test', ?, ?, gen_random_uuid(), 1, ?, ?,"
            + " ?::jsonb)",
        id,
        room,
        next,
        prev,
        hash,
        side,
        type,
        id.toString(),
        Timestamp.from(at),
        target,
        payload);
    return id;
  }
}
