package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.service.S3DeleteOutbox;
import com.chilsuitjo.back.photo.entity.Photo;
import com.chilsuitjo.back.photo.entity.PhotoVisibility;
import com.chilsuitjo.back.photo.repository.PhotoRepository;
import com.chilsuitjo.back.photo.repository.PhotoVisibilityRepository;
import com.chilsuitjo.back.photo.rule.EraseReason;
import com.chilsuitjo.back.room.service.WithdrawalPaymentEvidence;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 탈퇴 시각으로 증빙 사진을 가리고, 같은 트랜잭션에서 파일 삭제와 삭제 감사를 남긴다(06 KEEP-4b, 03 6-4). */
@Service
@RequiredArgsConstructor
class PaymentEvidenceErasure implements WithdrawalPaymentEvidence {

  private final PhotoRepository photos;
  private final PhotoVisibilityRepository visibilities;
  private final S3DeleteOutbox fileDeletes;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void eraseOnWithdrawal(UUID roomRecordId, PartySide withdrawerSide, Instant at) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(withdrawerSide, "withdrawerSide");
    Objects.requireNonNull(at, "at");

    List<Photo> evidence = photos.findPaymentEvidence(roomRecordId, withdrawerSide);
    Map<UUID, PhotoVisibility> states =
        visibilities.findAllById(evidence.stream().map(Photo::getId).toList()).stream()
            .collect(Collectors.toMap(PhotoVisibility::getPhotoId, Function.identity()));
    for (Photo photo : evidence) {
      PhotoVisibility state = states.get(photo.getId());
      if (state == null) {
        throw new IllegalStateException("사진 공개 상태가 없어요: " + photo.getId());
      }
      if (state.getErasedAt() == null) {
        state.erase(at, EraseReason.WITHDRAWAL);
        fileDeletes.schedule(photo.getOriginalKey(), photo.getThumbKey(), at);
        visibilities.insertWithdrawalAudit(photo.getId(), at);
      }
    }
  }
}
