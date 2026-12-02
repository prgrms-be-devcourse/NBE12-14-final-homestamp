package com.chilsuitjo.back.action.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.action.dto.ActionCommand;
import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.DigestField;
import com.chilsuitjo.back.action.dto.DigestInput;
import com.chilsuitjo.back.action.entity.ActionRecord;
import com.chilsuitjo.back.action.rule.ActionHash;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionChainVerifier.Kind;
import com.chilsuitjo.back.action.service.ActionChainVerifier.Result;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.repair.entity.RepairContent;
import com.chilsuitjo.back.repair.repository.RepairContentDigestSource;
import com.chilsuitjo.back.repair.repository.RepairStateStore;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 행동 체인 검증(#749, 05 2-10 「해시 체인」). 진짜 {@code JpaActionWriter}로 쓴 체인을 SQL로 바꿔 보고 처음 깨진 번호와 종류를 본다.
 *
 * <p>행동·삭제 기록은 트리거가 UPDATE·DELETE를 막으므로, 바꾸는 쪽은 DB 소유자(시험 DB는 superuser)가 {@code
 * session_replication_role = replica}로 트리거를 끈 것을 흉내 낸다. 검증이 잡아야 하는 것이 바로 이런 직접 수정이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties =
        "spring.datasource.hikari.connection-init-sql=SET search_path TO state, record, log, public")
@Transactional
@ActiveProfiles("test")
class ActionChainVerifierTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private ActionWriter writer;
  @Autowired private JdbcTemplate jdbc;
  @PersistenceContext private EntityManager entityManager;

  private final Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);
  private final Actor tenant = Actor.member(UUID.randomUUID()).withSide(PartySide.TENANT);
  private UUID room;
  private UUID repair;
  private UUID content;
  private UUID paymentVersion;
  private ActionChainVerifier verifier;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    room = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        room);
    repair = repairCase(room);
    jdbc.update(
        "INSERT INTO member (id, status, created_at, version) VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        tenant.memberId());
    // 쪽 경계를 여러 번 넘게 작은 쪽으로 읽는다. 내용 지문은 운영 명령과 같이 수리 내용 포트만 둔다
    verifier = new ActionChainVerifier(jdbc, List.of(new RepairContentDigestSource(jdbc)), 2);
  }

  @Test
  void 여러_행동을_쓴_체인은_맞다() {
    List<ActionEntry> written = flow(5);

    Result result = verifier.verify(room);

    assertThat(result.ok()).isTrue();
    assertThat(result.checked()).isEqualTo(written.size());
    assertThat(result.firstBrokenSeq()).isNull();
    // 하자 등록(만든 판)과 하자 응답(본 판) 두 행동의 수리 내용 지문을 다시 계산했다
    assertThat(result.contentChecked()).isEqualTo(2);
    assertThat(result.contentSkipped()).isZero();
  }

  @Test
  void 행동이_없는_호실은_맞고_센_것이_없다() {
    assertThat(verifier.verify(room)).isEqualTo(new Result(room, null, null, 0, 0, 0));
  }

  @Test
  void 수리_내용_판의_설명을_SQL로_바꾸면_그_판을_본_첫_행동에서_내용이_다르다() {
    flow(4);

    tamper("UPDATE repair_content SET description = '바꾼 설명' WHERE id = ?", content);

    // 2번(등록)은 체인이 맞지만 지금 판으로 다시 계산한 지문이 저장된 지문과 다르다
    assertBroken(Kind.CONTENT_MISMATCH, 2, 1);
  }

  @Test
  void 본_판이_없어지면_내용이_다르다() {
    flow(4);

    tamper("DELETE FROM repair_content WHERE id = ?", content);

    assertBroken(Kind.CONTENT_MISMATCH, 2, 1);
  }

  @Test
  void 지불처럼_포트가_없는_판의_지문은_확인_안_함으로_세고_맞다() {
    flow(2);
    UUID payment = payment(room, repair);
    writer.write(
        new ActionCommand(
            room,
            tenant,
            ActionType.RECORD_PAYMENT,
            "pay",
            ActionTarget.of(TargetKind.PAYMENT, payment),
            null,
            new DigestInput(
                "payment_version", paymentVersion, 1, List.of(new DigestField("amount", "10000"))),
            null,
            null),
        UUID.randomUUID(),
        at.plusSeconds(10));
    // 지불 판을 바꿔도 이번 검증으로는 드러나지 않는다(마감 뒤)
    tamper("UPDATE payment_version SET amount = 1 WHERE id = ?", paymentVersion);

    Result result = verifier.verify(room);

    assertThat(result.ok()).isTrue();
    assertThat(result.checked()).isEqualTo(3);
    assertThat(result.contentChecked()).isEqualTo(1);
    assertThat(result.contentSkipped()).isEqualTo(1);
  }

  @Test
  void 같은_수리_건_대상이라도_보충은_수리_내용으로_보지_않는다() {
    flow(2);
    writer.write(
        new ActionCommand(
            room,
            tenant,
            ActionType.SUPPLEMENT,
            "sup",
            ActionTarget.repairCase(repair),
            null,
            new DigestInput(
                "supplement", UUID.randomUUID(), 1, List.of(new DigestField("description", "더"))),
            null,
            null),
        UUID.randomUUID(),
        at.plusSeconds(10));

    Result result = verifier.verify(room);

    assertThat(result.ok()).isTrue();
    assertThat(result.contentChecked()).isEqualTo(1);
    assertThat(result.contentSkipped()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "reason = '바꾼 사유'",
        "payload = '{\"answer\": \"DISPUTE\"}'::jsonb",
        "created_at = created_at + interval '1 second'",
        "actor_side = 'LANDLORD'",
        "prev_hash = hash"
      })
  void 행동_한_칸을_SQL로_바꾸면_그_번호에서_해시가_다르다(String change) {
    flow(4);

    tamper("UPDATE action SET " + change + " WHERE room_record_id = ? AND room_seq = 2", room);

    assertBroken(Kind.HASH_MISMATCH, 2, 1);
  }

  @Test
  void 칸과_해시를_함께_다시_계산해_바꾸면_다음_번호에서_이전_해시가_다르다() {
    flow(4);
    ActionRecord second = stored(2);
    ActionHash.Input changed = withReason(readBack(second), "바꾼 사유");

    tamper(
        "UPDATE action SET reason = ?, hash = ? WHERE room_record_id = ? AND room_seq = 2",
        "바꾼 사유",
        ActionHash.compute(changed),
        room);

    assertBroken(Kind.PREV_MISMATCH, 3, 2);
  }

  @Test
  void 마지막_행동을_다시_계산해_바꾸면_체인_머리와_다르다() {
    flow(3);
    ActionHash.Input changed = withReason(readBack(stored(3)), "바꾼 사유");

    tamper(
        "UPDATE action SET reason = ?, hash = ? WHERE room_record_id = ? AND room_seq = 3",
        "바꾼 사유",
        ActionHash.compute(changed),
        room);

    assertBroken(Kind.HEAD_MISMATCH, 3, 3);
  }

  @Test
  void 탈퇴로_지운_행동은_삭제_기록으로_건너뛴다() {
    List<ActionEntry> written = flow(5);
    eraseAsDraft(written.get(1));
    eraseAsDraft(written.get(2));
    eraseAsDraft(written.get(4)); // 마지막 번호도 지운다(머리는 그대로 5)

    Result result = verifier.verify(room);

    assertThat(result.ok()).isTrue();
    assertThat(result.checked()).isEqualTo(5);
  }

  @Test
  void 지운_행동의_삭제_기록이_없으면_그_번호가_끊긴다() {
    List<ActionEntry> written = flow(4);
    eraseAsDraft(written.get(1));

    tamper("DELETE FROM deletion_log WHERE chain_room_id = ? AND room_seq = 2", room);

    assertBroken(Kind.GAP, 2, 1);
  }

  @Test
  void 삭제_기록의_해시를_바꾸면_다음_번호에서_이전_해시가_다르다() {
    List<ActionEntry> written = flow(4);
    eraseAsDraft(written.get(1));

    tamper(
        "UPDATE deletion_log SET action_hash = ? WHERE chain_room_id = ? AND room_seq = 2",
        new byte[32],
        room);

    assertBroken(Kind.PREV_MISMATCH, 3, 2);
  }

  @Test
  void 끝_행동이_기록_없이_사라지면_머리_번호에서_끊긴다() {
    flow(3);

    tamper("DELETE FROM action WHERE room_record_id = ? AND room_seq = 3", room);

    assertBroken(Kind.GAP, 3, 2);
  }

  @Test
  void 남은_행동과_삭제_기록이_같은_번호에_다_있으면_끊김이다() {
    List<ActionEntry> written = flow(3);
    insertAudit(written.get(1));

    assertBroken(Kind.DUPLICATE, 2, 1);
  }

  @Test
  void 체인_머리의_해시가_다르면_머리가_다르다() {
    flow(3);

    tamper(
        "UPDATE action_chain_head SET last_hash = ? WHERE room_record_id = ?", new byte[32], room);

    assertBroken(Kind.HEAD_MISMATCH, 3, 3);
  }

  @Test
  void 체인_머리가_마지막_행동보다_작으면_머리가_다르다() {
    flow(3);

    tamper("UPDATE action_chain_head SET last_seq = 2 WHERE room_record_id = ?", room);

    assertBroken(Kind.HEAD_MISMATCH, 3, 3);
  }

  @Test
  void 행동이_있는데_체인_머리가_없으면_머리가_다르다() {
    flow(2);

    tamper("DELETE FROM action_chain_head WHERE room_record_id = ?", room);

    assertBroken(Kind.HEAD_MISMATCH, 2, 2);
  }

  @Test
  void 모르는_해시_형식_버전은_깨졌다고_하지_않고_확인하지_못한다() {
    flow(3);

    tamper("UPDATE action SET hash_version = 2 WHERE room_record_id = ? AND room_seq = 2", room);

    assertBroken(Kind.UNSUPPORTED_VERSION, 2, 1);
  }

  @Test
  void 호실_목록은_ID_순으로_쪽을_나눠_준다() {
    flow(1);
    UUID other = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '다른 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        other);
    writer.write(
        new ActionCommand(
            other, tenant, ActionType.CREATE_ROOM, "other", null, null, null, null, null),
        UUID.randomUUID(),
        at);

    List<UUID> seen = new ArrayList<>();
    UUID after = ActionChainVerifier.FIRST;
    for (List<UUID> page = verifier.roomsAfter(after, 1);
        !page.isEmpty();
        page = verifier.roomsAfter(after, 1)) {
      seen.addAll(page);
      after = page.getLast();
    }

    assertThat(seen).contains(room, other).doesNotHaveDuplicates();
  }

  private void assertBroken(Kind kind, long seq, long checked) {
    Result result = verifier.verify(room);
    assertThat(result.kind()).isEqualTo(kind);
    assertThat(result.firstBrokenSeq()).isEqualTo(seq);
    assertThat(result.checked()).isEqualTo(checked);
  }

  /** 수리 건의 1번 판 지문 재료. 수리 서비스가 넘기는 것과 같다({@code RepairStateStore.digest}). */
  private DigestInput seenContent() {
    entityManager.flush();
    return RepairStateStore.digest(entityManager.find(RepairContent.class, content));
  }

  private UUID payment(UUID roomId, UUID repairCaseId) {
    UUID id = UUID.randomUUID();
    paymentVersion = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO payment (id, room_record_id, repair_case_id, current_version_id,
          confirm_strength, created_at, version)
        VALUES (?, ?, ?, ?, 'ONE_SIDE', CURRENT_TIMESTAMP, 0)
        """,
        id,
        roomId,
        repairCaseId,
        paymentVersion);
    jdbc.update(
        """
        INSERT INTO payment_version (id, room_record_id, payment_id, no, payer_kind, payee_kind,
          amount, paid_on, recorded_by_side, created_at)
        VALUES (?, ?, ?, 1, 'TENANT', 'VENDOR', 10000, CURRENT_DATE, 'TENANT', CURRENT_TIMESTAMP)
        """,
        paymentVersion,
        roomId,
        id);
    return id;
  }

  /**
   * 여러 모양의 행동을 이어 쓴다: 호실 자체 대상, 내용 지문·대상이 있는 행동, 사유·payload·본 번호가 있는 응답, 링크 주체, 서버 행동. 요청마다 1초씩
   * 늦춘다.
   */
  private List<ActionEntry> flow(int count) {
    List<ActionEntry> written = new ArrayList<>();
    Actor link = Actor.link(UUID.randomUUID(), PartySide.LANDLORD);
    for (int i = 1; i <= count; i++) {
      String key = "k" + i;
      ActionCommand command =
          switch (i % 4) {
            case 1 -> command(tenant, ActionType.CREATE_ROOM, key, null, null, null);
            case 2 ->
                command(
                        tenant,
                        ActionType.REGISTER,
                        key,
                        ActionTarget.repairCase(repair),
                        null,
                        null)
                    .withContent(seenContent());
            case 3 ->
                command(
                        link,
                        ActionType.RESPOND_DEFECT,
                        key,
                        ActionTarget.repairCase(repair),
                        "아직 확인 중",
                        Map.of("answer", "NEED_MORE"))
                    .withContent(seenContent());
            default -> command(Actor.server(), ActionType.RENOTIFY, key, null, null, null);
          };
      written.add(writer.write(command, UUID.randomUUID(), at.plusSeconds(i)));
    }
    return written;
  }

  private ActionCommand command(
      Actor actor,
      ActionType type,
      String key,
      ActionTarget target,
      String reason,
      Map<String, Object> payload) {
    return new ActionCommand(
        room, actor, type, key, target, reason == null ? null : 1, null, reason, payload);
  }

  /** 트리거를 끄고 바꾼다(DB 소유자의 직접 수정). 같은 시험 트랜잭션이라 끝나면 되돌아간다. */
  private void tamper(String sql, Object... args) {
    entityManager.flush();
    entityManager.clear();
    jdbc.execute("SET LOCAL session_replication_role = replica");
    jdbc.update(sql, args);
    jdbc.execute("SET LOCAL session_replication_role = origin");
  }

  /** 탈퇴 때 초안 지우기(05 2-10)를 흉내 낸다. {@code JpaActionWriterTest}와 같다. 체인 머리는 건드리지 않는다. */
  private void eraseAsDraft(ActionEntry action) {
    insertAudit(action);
    jdbc.execute("SET LOCAL app.purge = 'on'");
    jdbc.update("DELETE FROM action WHERE id = ?", action.id());
    jdbc.execute("SET LOCAL app.purge = 'off'");
  }

  private void insertAudit(ActionEntry action) {
    entityManager.flush();
    entityManager.clear();
    jdbc.update(
        """
        INSERT INTO deletion_log (id, target_kind, target_id, reason, chain_room_id,
          room_seq, prev_hash, action_hash, created_at)
        SELECT ?, 'ACTION', id, 'WITHDRAWAL', room_record_id, room_seq, prev_hash, hash, CURRENT_TIMESTAMP
        FROM action WHERE id = ?
        """,
        UUID.randomUUID(),
        action.id());
  }

  private ActionRecord stored(long seq) {
    entityManager.flush();
    entityManager.clear();
    return entityManager
        .createQuery(
            "select a from ActionRecord a where a.roomRecordId = :room and a.roomSeq = :seq",
            ActionRecord.class)
        .setParameter("room", room)
        .setParameter("seq", seq)
        .getSingleResult();
  }

  private static ActionHash.Input readBack(ActionRecord a) {
    return new ActionHash.Input(
        a.getHashVersion(),
        a.getRoomRecordId(),
        a.getRoomSeq(),
        a.getPrevHash(),
        a.getContentDigest(),
        a.getActorMemberId(),
        a.getActorSide(),
        a.getActorKey(),
        a.getType(),
        a.getIdempotencyKey(),
        a.getSeenVersionNo(),
        a.getReason(),
        a.getPayload() == null ? null : JSON.readValue(a.getPayload(), Object.class),
        a.targetColumn(),
        a.targetId(),
        a.getCreatedAt(),
        a.getRequestId());
  }

  private static ActionHash.Input withReason(ActionHash.Input in, String reason) {
    return new ActionHash.Input(
        in.hashVersion(),
        in.roomRecordId(),
        in.roomSeq(),
        in.prevHash(),
        in.contentDigest(),
        in.actorMemberId(),
        in.actorSide(),
        in.actorKey(),
        in.type(),
        in.idempotencyKey(),
        in.seenVersionNo(),
        reason,
        in.payload(),
        in.targetColumn(),
        in.targetId(),
        in.createdAt(),
        in.requestId());
  }

  private UUID repairCase(UUID roomId) {
    UUID id = UUID.randomUUID();
    content = UUID.randomUUID();
    UUID part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO room_part (id, room_record_id, zone, name, sort_order, created_at, version)
        VALUES (?, ?, '안방', '천장', 0, CURRENT_TIMESTAMP, 0)
        """,
        part,
        roomId);
    jdbc.update(
        """
        INSERT INTO repair_case (id, room_record_id, current_content_id, status, defect_ack,
          money_status, created_by_side, created_at, version)
        VALUES (?, ?, ?, 'NOT_STARTED', 'PENDING', 'UNDECIDED', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id,
        roomId,
        content);
    jdbc.update(
        """
        INSERT INTO repair_content (id, room_record_id, repair_case_id, no, room_part_id, title,
          created_by_side, created_at)
        VALUES (?, ?, ?, 1, ?, '누수', 'TENANT', CURRENT_TIMESTAMP)
        """,
        content,
        roomId,
        id,
        part);
    return id;
  }
}
