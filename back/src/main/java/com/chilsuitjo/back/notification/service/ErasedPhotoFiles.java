package com.chilsuitjo.back.notification.service;

/**
 * 지운 사진의 파일 한 쌍을 저장소에서 지운다(06 PHO-5b). {@link S3DeleteWorker}가 부르고 photo가 사진 저장소로 구현한다(사진 버킷이 있을
 * 때만). notification은 photo 저장소를 직접 부르지 않는다.
 *
 * <p>트랜잭션 밖에서 부른다. 없는 키여도 성공이다(다시 불러도 같다). 하나라도 지우지 못하면 예외를 던진다. 그때 원본만 지워졌을 수 있고 작업자가 둘 다 다시 지운다.
 */
public interface ErasedPhotoFiles {

  void delete(String originalKey, String thumbKey);
}
