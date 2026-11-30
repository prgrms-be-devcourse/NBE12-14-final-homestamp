package com.chilsuitjo.back.photo.repository;

import com.chilsuitjo.back.photo.entity.Photo;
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

  /** 이 원본을 가린 사본(06 PHO-5d). 원본은 한 번만 지울 수 있어 사본도 많아야 하나다. */
  @Query("select p.id from Photo p where p.redactedFromPhotoId = :id")
  Optional<UUID> findIdByRedactedFromPhotoId(@Param("id") UUID originalId);

  /** 이 정식 키로 이미 붙은 사진이 있나({@code UNIQUE(original_key)}, 같은 표로 두 번 확정하지 않음). */
  boolean existsByOriginalKey(String originalKey);
}
