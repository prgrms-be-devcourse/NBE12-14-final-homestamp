package com.chilsuitjo.back.photo.service;

import com.chilsuitjo.back.global.config.ConditionalOnPhotoBucket;
import com.chilsuitjo.back.notification.service.ErasedPhotoFiles;
import com.chilsuitjo.back.photo.repository.PhotoObjectStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 지운 사진 파일을 사진 버킷에서 지운다(06 PHO-5b, notification {@link ErasedPhotoFiles}의 photo 구현). 원본을 먼저, 썸네일을
 * 그다음 지운다. {@link PhotoObjectStore#delete}는 없는 키도 성공이라 다시 불러도 같다. {@code photos/} 밖의 키는 지우지 않는다.
 */
@Service
@ConditionalOnPhotoBucket
@RequiredArgsConstructor
class ObjectStoreErasedPhotoFiles implements ErasedPhotoFiles {

  private static final String PHOTOS = "photos/";

  private final PhotoObjectStore store;

  @Override
  public void delete(String originalKey, String thumbKey) {
    if (!originalKey.startsWith(PHOTOS) || !thumbKey.startsWith(PHOTOS)) {
      throw new IllegalArgumentException("사진 폴더 밖의 파일은 지우지 않아요");
    }
    store.delete(originalKey);
    store.delete(thumbKey);
  }
}
