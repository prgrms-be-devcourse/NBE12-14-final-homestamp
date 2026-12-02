package com.chilsuitjo.back.photo.repository;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.photo.entity.Photo;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 사진 카드({@code record.photo}). 덧붙이기만 한다. */
public interface PhotoRepository extends JpaRepository<Photo, UUID> {

  /** 사진 상태 변경 전에 잠글 호실을 찾는다. 사진의 호실 ID는 등록 뒤 바뀌지 않는다. */
  @Query("select p.roomRecordId from Photo p where p.id = :id")
  Optional<UUID> findRoomRecordIdById(@Param("id") UUID id);

  Optional<Photo> findByIdAndRoomRecordId(UUID id, UUID roomRecordId);

  /** 지불에 바로 붙인 사진과 지불을 고친 내용에 다시 붙인 사진(06 KEEP-4b, 4-6 resubmit). */
  @Query(
      """
      select p from Photo p
      where p.roomRecordId = :room and p.uploadedBySide = :side
        and (p.paymentId is not null or exists (
          select 1 from CorrectionRequest c
          where c.id = p.correctionRequestId and c.roomRecordId = :room and c.paymentId is not null
        ))
      """)
  List<Photo> findPaymentEvidence(@Param("room") UUID roomRecordId, @Param("side") PartySide side);

  /** 이 원본을 가린 사본(06 PHO-5d). 원본은 한 번만 지울 수 있어 사본도 많아야 하나다. */
  @Query("select p.id from Photo p where p.redactedFromPhotoId = :id")
  Optional<UUID> findIdByRedactedFromPhotoId(@Param("id") UUID originalId);

  /** 이미 이 업로드 표로 확정된 사진이 있는지 본다. 정식 키의 복사 시도와 무관하다. */
  @Query(
      value = "SELECT EXISTS (SELECT 1 FROM record.photo WHERE upload_original_key = :key)",
      nativeQuery = true)
  boolean existsByUploadOriginalKey(@Param("key") String key);

  /**
   * 이 정식 원본 키({@code photos/…})를 가리키는 카드가 있는지 본다(고아 사진 확인, #554). 복사는 시도마다 다른 키에 하므로 겹친 제출에서 진 시도의
   * 키에는 카드가 없다.
   */
  @Query(
      value = "SELECT EXISTS (SELECT 1 FROM record.photo WHERE original_key = :key)",
      nativeQuery = true)
  boolean existsByOriginalKey(@Param("key") String originalKey);
}
