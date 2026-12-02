package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.room.service.RoomWithdrawalService;
import com.chilsuitjo.back.room.service.WithdrawalPaymentEvidence;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;

/** KEEP-4b 탈퇴 포트의 공개 상태·파일 삭제·삭제 감사 줄을 실제 DB에서 확인한다. */
@AutoConfigureMockMvc
class PaymentEvidenceErasureTest extends PhotoAttachTestSupport {

  private static final Instant WITHDRAWN_AT = NOW.plusSeconds(60);

  @Autowired private WithdrawalPaymentEvidence erasure;
  @Autowired private MockMvc mvc;
  @Autowired private RoomWithdrawalService roomWithdrawal;

  @Test
  void 탈퇴한_측의_지불_증빙만_가리고_파일_삭제와_삭제_감사를_한_번_남긴다() throws Exception {
    UUID payment = recordPayment(tenant, PartySide.TENANT, 82_000, 2);
    List<UUID> evidence = evidenceOf(payment);
    UUID alreadyErased = evidence.getFirst();
    UUID target = evidence.getLast();
    UUID counterpart =
        evidenceOf(recordPayment(landlord, PartySide.LANDLORD, 93_000, 1)).getFirst();
    UUID repairPhoto = attach(upload()).getFirst().photoId();
    UUID correctionPhoto = resubmittedPaymentEvidence(payment);
    mvc.perform(
            post("/api/photos/{id}/erase", alreadyErased)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "erase-before-withdrawal"))
        .andExpect(status().isOk());
    Map<String, Object> previousErasure = visibility(alreadyErased);
    Map<String, Object> photo = photoRow(target);
    Map<String, Object> paymentBefore = paymentFacts(payment);
    long actionCount = actionCount();
    long auditWriteCountBefore = auditWriteCount();

    transaction.executeWithoutResult(status -> {
      lockRoom();
      erasure.eraseOnWithdrawal(room, PartySide.TENANT, WITHDRAWN_AT);
    });
    transaction.executeWithoutResult(status -> {
      lockRoom();
      erasure.eraseOnWithdrawal(room, PartySide.TENANT, WITHDRAWN_AT.plusSeconds(1));
    });

    Map<String, Object> erased = visibility(target);
    assertThat(erased).containsEntry("erase_reason", "WITHDRAWAL");
    assertThat(instant(erased.get("erased_at"))).isEqualTo(WITHDRAWN_AT);
    assertThat(visibility(correctionPhoto)).isEqualTo(erased);
    assertThat(visibility(alreadyErased)).isEqualTo(previousErasure);
    assertThat(visibility(counterpart)).containsEntry("erase_reason", null);
    assertThat(visibility(repairPhoto)).containsEntry("erase_reason", null);
    assertThat(photoRow(target)).isEqualTo(photo);
    assertThat(paymentFacts(payment)).isEqualTo(paymentBefore);
    assertThat(actionCount()).isEqualTo(actionCount);

    assertThat(fileDeletes(target))
        .singleElement()
        .satisfies(row -> {
          assertThat(row)
              .containsEntry("kind", "S3_DELETE")
              .containsEntry("status", "PENDING")
              .containsEntry("original_key", photo.get("original_key"))
              .containsEntry("thumb_key", photo.get("thumb_key"));
          assertThat(instant(row.get("next_attempt_at"))).isEqualTo(WITHDRAWN_AT);
        });
    assertThat(fileDeletes(alreadyErased)).hasSize(1);
    assertThat(fileDeletes(correctionPhoto)).hasSize(1);
    assertThat(fileDeletes(counterpart)).isEmpty();
    assertThat(fileDeletes(repairPhoto)).isEmpty();

    assertPhotoFileAudit(target, WITHDRAWN_AT);
    assertPhotoFileAudit(correctionPhoto, WITHDRAWN_AT);
    assertThat(deletionLogs(alreadyErased)).isEmpty();
    assertThat(deletionLogs(counterpart)).isEmpty();
    assertThat(deletionLogs(repairPhoto)).isEmpty();
    assertThat(auditWriteCount()).isEqualTo(auditWriteCountBefore + 2);

    mvc.perform(
            post("/api/photos/view-urls")
                .with(loginAs(landlord))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"photoIds":["%s"],"variant":"ORIGINAL"}
                    """
                        .formatted(target)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].url").doesNotExist())
        .andExpect(jsonPath("$.items[0].erased.side").value("TENANT"))
        .andExpect(jsonPath("$.items[0].erased.reason").value("WITHDRAWAL"))
        .andExpect(jsonPath("$.items[0].erased.at").value(WITHDRAWN_AT.toString()));
  }

  @Test
  void 탈퇴가_롤백되면_공개_상태와_파일_삭제_예약과_삭제_감사도_되돌아간다() throws Exception {
    UUID payment = recordPayment(tenant, PartySide.TENANT, 82_000, 1);
    UUID photo = evidenceOf(payment).getFirst();
    long auditWriteCountBefore = auditWriteCount();

    assertThatThrownBy(() -> erasure.eraseOnWithdrawal(room, PartySide.TENANT, WITHDRAWN_AT))
        .isInstanceOf(IllegalTransactionStateException.class);
    transaction.executeWithoutResult(status -> {
      lockRoom();
      erasure.eraseOnWithdrawal(room, PartySide.TENANT, WITHDRAWN_AT);
      status.setRollbackOnly();
    });

    assertThat(visibility(photo))
        .containsEntry("erase_reason", null)
        .containsEntry("erased_at", null);
    assertThat(fileDeletes(photo)).isEmpty();
    assertThat(deletionLogs(photo)).isEmpty();
    assertThat(auditWriteCount()).isEqualTo(auditWriteCountBefore);
  }

  @Test
  void 공동_기록에서_탈퇴하면_증빙_파일을_지우고_내려받기에서_지운_사진으로_빠진다() throws Exception {
    connectedOnce();
    UUID withdrawerPhoto =
        evidenceOf(recordPayment(tenant, PartySide.TENANT, 82_000, 1)).getFirst();
    UUID remainingPhoto =
        evidenceOf(recordPayment(landlord, PartySide.LANDLORD, 93_000, 1)).getFirst();

    leave(tenant);

    assertThat(visibility(withdrawerPhoto)).containsEntry("erase_reason", "WITHDRAWAL");
    assertThat(instant(visibility(withdrawerPhoto).get("erased_at"))).isEqualTo(WITHDRAWN_AT);
    assertThat(fileDeletes(withdrawerPhoto)).hasSize(1);
    assertPhotoFileAudit(withdrawerPhoto, WITHDRAWN_AT);
    assertThat(visibility(remainingPhoto)).containsEntry("erase_reason", null);
    assertThat(fileDeletes(remainingPhoto)).isEmpty();

    String download =
        mvc.perform(get("/api/rooms/{id}/download", room).with(loginAs(landlord)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String erased = "$.record.photos[?(@.photoId == '" + withdrawerPhoto + "')]";
    assertThat(JsonPath.<List<Object>>read(download, erased + ".file"))
        .containsExactly((Object) null);
    assertThat(JsonPath.<List<String>>read(download, erased + ".erased.reason"))
        .containsExactly("WITHDRAWAL");
    assertThat(JsonPath.<List<String>>read(download, erased + ".erased.side"))
        .containsExactly("TENANT");
    assertThat(JsonPath.<List<String>>read(download, erased + ".erased.at"))
        .containsExactly(WITHDRAWN_AT.toString());
    assertThat(JsonPath.<List<String>>read(download, "$.photoBatches[*][*]"))
        .contains(remainingPhoto.toString())
        .doesNotContain(withdrawerPhoto.toString());
  }

  @Test
  void 혼자_쓴_호실에서_탈퇴하면_증빙은_그대로_두고_삭제_작업이_호실째_지운다() throws Exception {
    UUID photo = evidenceOf(recordPayment(tenant, PartySide.TENANT, 82_000, 1)).getFirst();

    leave(tenant);

    assertThat(visibility(photo)).containsEntry("erase_reason", null);
    assertThat(fileDeletes(photo)).isEmpty();
    assertThat(deletionLogs(photo)).isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT target_kind FROM state.withdrawal_purge_target WHERE room_record_id = ?",
                String.class,
                room))
        .containsExactly("ROOM_RECORD");
  }

  /** 상대 측 회원이 연결된 적 있는 호실로 만든다: 탈퇴하면 공동 기록(WithdrawalFate.SHARED)이다. */
  private void connectedOnce() {
    jdbc.update(
        "UPDATE state.room_record SET counterpart_first_connected_at = ? WHERE id = ?",
        java.sql.Timestamp.from(NOW),
        room);
  }

  /** 탈퇴의 호실 쪽 일만 한 트랜잭션에서 한다(회원 가림은 member 몫이라 여기서는 보지 않음). */
  private void leave(UUID memberId) {
    transaction.executeWithoutResult(status -> {
      List<UUID> locked = roomWithdrawal.lockRoomsOf(memberId);
      assertThat(roomWithdrawal.leave(memberId, locked, WITHDRAWN_AT)).isTrue();
    });
  }

  private UUID recordPayment(UUID memberId, PartySide side, int amount, int photoCount)
      throws Exception {
    var tickets = new ArrayList<String>();
    for (int i = 0; i < photoCount; i++) {
      tickets.add("\"" + uploadTicket(memberId) + "\"");
    }
    String response =
        mvc.perform(
                post("/api/repair-cases/{id}/payments", repairCase)
                    .with(loginAs(memberId))
                    .header("Idempotency-Key", "pay-" + side)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"payer":{"kind":"%s"},"payee":{"kind":"VENDOR"},"amount":%d,
                         "paidOn":"2026-11-25","uploadTickets":[%s]}
                        """
                            .formatted(side, amount, String.join(",", tickets))))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(JsonPath.read(response, "$.id"));
  }

  private UUID resubmittedPaymentEvidence(UUID payment) throws Exception {
    mvc.perform(
            post("/api/payments/{id}/respond", payment)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "confirm-payment")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"answer":"ACK","seenVersionNo":1}
                    """))
        .andExpect(status().isOk());
    String correctionResponse =
        mvc.perform(
                post("/api/corrections")
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "correct-payment")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"targetKind":"PAYMENT","targetId":"%s","reason":"정확한 금액으로 고쳐요",
                         "changes":[{"field":"amount","newValue":83000}]}
                        """
                            .formatted(payment)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String correction = JsonPath.read(correctionResponse, "$.correctionIds[0]");
    mvc.perform(
            post("/api/corrections/{id}/respond", correction)
                .with(loginAs(landlord))
                .header("Idempotency-Key", "review-correction")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"answer":"NEED_MORE","seenVersionNo":1,"reason":"이체 확인증을 더 올려 주세요"}
                    """))
        .andExpect(status().isOk());
    String retryResponse =
        mvc.perform(
                post("/api/corrections/{id}/resubmit", correction)
                    .with(loginAs(tenant))
                    .header("Idempotency-Key", "resubmit-payment")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"uploadTickets":["%s"]}
                        """
                            .formatted(uploadTicket(tenant))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String retry = JsonPath.read(retryResponse, "$.correctionId");
    return jdbc.queryForObject(
        "SELECT id FROM record.photo WHERE correction_request_id = ?",
        UUID.class,
        UUID.fromString(retry));
  }

  private String uploadTicket(UUID memberId) {
    byte[] jpeg = TestJpegs.redrawn();
    Upload upload = signed(signer, room, memberId, jpeg, jpeg, NOW.plusSeconds(120));
    store.put(upload.pendingOriginal(), jpeg);
    store.put(upload.pendingThumb(), jpeg);
    return upload.ticket();
  }

  private List<UUID> evidenceOf(UUID payment) {
    return jdbc.queryForList(
        "SELECT id FROM record.photo WHERE payment_id = ? ORDER BY sort_order",
        UUID.class,
        payment);
  }

  private Map<String, Object> paymentFacts(UUID payment) {
    return jdbc.queryForMap(
        """
        SELECT v.amount, v.paid_on, p.response, p.confirm_strength, p.current_version_id
        FROM state.payment p JOIN record.payment_version v ON v.id = p.current_version_id
        WHERE p.id = ?
        """,
        payment);
  }

  private Map<String, Object> visibility(UUID photo) {
    return jdbc.queryForMap(
        "SELECT erased_at, erase_reason FROM state.photo_visibility WHERE photo_id = ?", photo);
  }

  private List<Map<String, Object>> fileDeletes(UUID photo) {
    return jdbc.queryForList(
        """
        SELECT o.kind, o.status, o.next_attempt_at, o.payload->>'originalKey' AS original_key,
               o.payload->>'thumbKey' AS thumb_key
        FROM state.outbox o JOIN record.photo p ON o.dedupe_key = 's3-delete:' || p.original_key
        WHERE p.id = ?
        """,
        photo);
  }

  private void assertPhotoFileAudit(UUID photoId, Instant at) {
    Map<String, Object> audit =
        assertThat(deletionLogs(photoId))
            .singleElement()
            .satisfies(row -> {
              assertThat(row)
                  .containsEntry("target_kind", "PHOTO_FILE")
                  .containsEntry("target_id", photoId)
                  .containsEntry("reason", "WITHDRAWAL")
                  .containsEntry("phone_hmac", null)
                  .containsEntry("chain_room_id", null)
                  .containsEntry("room_seq", null)
                  .containsEntry("prev_hash", null)
                  .containsEntry("action_hash", null);
              assertThat(instant(row.get("created_at"))).isEqualTo(at);
            })
            .actual();
    UUID auditId = (UUID) audit.get("id");
    List<Map<String, Object>> outboxes =
        jdbc.queryForList(
            """
            SELECT kind, status, attempts, payload->>'deletionLogId' AS deletion_log_id,
                   next_attempt_at, created_at
            FROM state.outbox
            WHERE dedupe_key = ?
            """,
            "audit:" + auditId);
    assertThat(outboxes)
        .singleElement()
        .satisfies(row -> {
          assertThat(row)
              .containsEntry("kind", "AUDIT_WRITE")
              .containsEntry("status", "PENDING")
              .containsEntry("attempts", 0)
              .containsEntry("deletion_log_id", auditId.toString());
          assertThat(instant(row.get("next_attempt_at"))).isEqualTo(at);
          assertThat(instant(row.get("created_at"))).isEqualTo(at);
        });
  }

  private List<Map<String, Object>> deletionLogs(UUID photoId) {
    return jdbc.queryForList(
        """
        SELECT id, target_kind, target_id, reason, phone_hmac,
               chain_room_id, room_seq, prev_hash, action_hash, created_at
        FROM log.deletion_log
        WHERE target_id = ?
        """,
        photoId);
  }

  private long auditWriteCount() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.outbox WHERE kind = 'AUDIT_WRITE'", Long.class);
  }

  private long actionCount() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM record.action WHERE room_record_id = ?", Long.class, room);
  }
}
