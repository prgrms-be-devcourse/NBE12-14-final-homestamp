package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.photo.dto.ErasedPhoto;
import com.chilsuitjo.back.photo.repository.PhotoVisibilityRepository;
import com.chilsuitjo.back.photo.repository.PhotoVisibilityRepository.ErasedRow;
import com.chilsuitjo.back.photo.rule.EraseReason;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴로 파일을 지운 사진을 다른 도메인이 읽는 창구(06 KEEP-4b, #775 5번). 탈퇴 때 지운 지불 증빙은 {@code ERASE_PHOTO} 행동을 남기지
 * 않아서({@link PaymentEvidenceErasure}) 행동 기록만으로 만드는 내려받기가 지운 사진으로 알 수 없다. 그래서 공개 상태({@code
 * photo_visibility})에서 읽는다.
 */
@Service
@RequiredArgsConstructor
public class WithdrawalErasedPhotos {

  private final PhotoVisibilityRepository visibilities;

  /**
   * 이 호실에서 탈퇴로 파일을 지운 사진과 그 흔적. 지운 측은 올린 측(불변식 16), 사유는 {@code WITHDRAWAL}이다. 권한은 부르는 쪽이 이미 확인했다.
   *
   * @return 사진 ID → 지운 흔적. 없으면 빈 맵
   */
  @Transactional(readOnly = true)
  public Map<UUID, ErasedPhoto> of(UUID roomRecordId) {
    return visibilities.findErased(roomRecordId, EraseReason.WITHDRAWAL).stream()
        .collect(
            Collectors.toUnmodifiableMap(
                ErasedRow::getPhotoId,
                row -> new ErasedPhoto(row.getSide(), row.getErasedAt(), EraseReason.WITHDRAWAL)));
  }
}
