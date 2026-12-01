package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.global.config.ConditionalOnPhotoBucket;
import com.chilsuitjo.back.notification.service.OrphanCheckOutbox.DueCheck;
import com.chilsuitjo.back.notification.service.OrphanPhotoFiles;
import com.chilsuitjo.back.photo.repository.PhotoObjectStore;
import com.chilsuitjo.back.photo.repository.PhotoRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 카드 없는 정식 사진 파일을 지운다(OPS-2, 05 불변식 17, notification {@link OrphanPhotoFiles}의 photo 구현, #554).
 * 작업자가 확인 줄을 지우는 중으로 커밋한 뒤 트랜잭션 밖에서 부른다.
 *
 * <ol>
 *   <li>원본 키를 가리키는 카드가 있으면 지우지 않는다({@code KEPT}). 카드는 원본·썸네일을 한 행에 가지므로 한 번만 본다. 지우는 중에는 카드 저장이
 *       거절되므로({@code OrphanCheckOutbox.clear}) 이 확인 뒤에 카드가 생기지 않는다
 *   <li>원본, 썸네일 순서로 지운다. 키마다 지우기 직전에 시계를 다시 읽어, 가져간 시각({@code claimed.checkAt()})부터 {@code
 *       app.outbox.recovery.stale-after}의 절반이 지났으면 지우지 않고 멈춘다({@code STOPPED}). 다른 작업자가 그 줄을 다시 가져갈
 *       수 있는 때가 오기 전에 이 작업자의 마지막 삭제가 끝나게 하려는 것이다. 호출 하나가 그 절반보다 짧다는 것은 {@code S3Config}가 기동 때
 *       확인한다(#555). 그 둘이 함께여야 늦게 닿은 삭제가 그 뒤 같은 키로 다시 등록한 사진을 지우지 않는다(#541 리뷰)
 *   <li>둘 다 지웠으면 {@code DELETED}. 없는 키를 지워도 성공이다. 저장소가 실패하면 예외를 그대로 던진다(줄은 지우는 중으로 남아 다시 꺼낸다)
 * </ol>
 *
 * <p>사진 버킷이 있을 때만 생긴다({@link PhotoObjectStore}가 그때만 있다). 없으면 작업자는 아무것도 하지 않는다. 로그에 키를 남기지 않는다(키에 호실
 * ID가 있다).
 */
@Service
@ConditionalOnPhotoBucket
class PhotoOrphans implements OrphanPhotoFiles {

  private static final String PHOTOS = "photos/";

  private final PhotoRepository photos;
  private final PhotoObjectStore store;
  private final Clock clock;
  private final Duration deleteWindow;

  PhotoOrphans(
      PhotoRepository photos,
      PhotoObjectStore store,
      Clock clock,
      @Value("${app.outbox.recovery.stale-after:10m}") Duration staleAfter) {
    this.photos = photos;
    this.store = store;
    this.clock = clock;
    this.deleteWindow = staleAfter.dividedBy(2);
  }

  @Override
  public Swept sweep(DueCheck claimed) {
    String originalKey = claimed.files().originalKey();
    String thumbKey = claimed.files().thumbKey();
    if (!originalKey.startsWith(PHOTOS) || !thumbKey.startsWith(PHOTOS)) {
      throw new IllegalArgumentException("사진 폴더 밖의 파일은 지우지 않아요");
    }
    if (photos.existsByOriginalKey(originalKey)) {
      return Swept.KEPT;
    }
    Instant deadline = claimed.checkAt().plus(deleteWindow);
    for (String key : List.of(originalKey, thumbKey)) {
      if (!clock.instant().isBefore(deadline)) {
        return Swept.STOPPED;
      }
      store.delete(key);
    }
    return Swept.DELETED;
  }
}
