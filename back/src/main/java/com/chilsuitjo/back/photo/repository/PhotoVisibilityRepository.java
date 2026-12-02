package com.chilsuitjo.back.photo.repository;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.photo.entity.PhotoVisibility;
import com.chilsuitjo.back.photo.rule.EraseReason;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 사진 공개 상태({@code state.photo_visibility}). 사진 하나에 한 행. */
public interface PhotoVisibilityRepository extends JpaRepository<PhotoVisibility, UUID> {

  /** 지운 사진 한 장의 흔적: 지운 측(= 올린 측, 불변식 16)과 지운 시각. */
  interface ErasedRow {
    UUID getPhotoId();

    PartySide getSide();

    Instant getErasedAt();
  }

  /** 이 호실에서 그 사유로 지운 사진(05 2-8 {@code erase_reason}). 탈퇴로 지운 지불 증빙(KEEP-4b)은 행동이 없어 여기서만 알 수 있다. */
  @Query(
      """
      select v.photoId as photoId, p.uploadedBySide as side, v.erasedAt as erasedAt
      from PhotoVisibility v join Photo p on p.id = v.photoId
      where v.roomRecordId = :room and v.eraseReason = :reason
      """)
  List<ErasedRow> findErased(@Param("room") UUID roomRecordId, @Param("reason") EraseReason reason);

  /**
   * 탈퇴로 가린 지불 증빙 사진 한 장의 삭제 감사({@code PHOTO_FILE})와 {@code AUDIT_WRITE} 아웃박스 한 줄을 한 문장으로 남긴다(03
   * 6-4, 05 2-9). 모양은 탈퇴 함수({@code record.purge_member_acknowledgements}, V1)·{@code
   * SmsOptOutRepository}와 같다. 앱 역할은 {@code log.deletion_log}에 INSERT만 있어 {@code RETURNING}을 쓰지
   * 않는다(grants.sql).
   */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
          WITH audit AS (SELECT pg_catalog.uuidv7() AS id),
          logged AS (
            INSERT INTO log.deletion_log (id, target_kind, target_id, reason, created_at)
            SELECT id, 'PHOTO_FILE', :photoId, 'WITHDRAWAL', :at FROM audit
          )
          INSERT INTO state.outbox
            (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version)
          SELECT pg_catalog.uuidv7(), 'AUDIT_WRITE', 'audit:' || id,
                 jsonb_build_object('deletionLogId', id), 'PENDING', 0, :at, :at, 0
          FROM audit
          """,
      nativeQuery = true)
  int insertWithdrawalAudit(@Param("photoId") UUID photoId, @Param("at") Instant at);
}
