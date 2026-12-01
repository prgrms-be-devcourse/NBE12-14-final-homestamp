package com.chilsuitjo.back.notification.service;

/**
 * 확인 시각이 지난 고아 사진 확인 줄 하나를 처리한다(05 불변식 17, 04 5-1 "고아 파일 확인", #554). {@link OrphanCheckWorker}가 부르고
 * photo가 사진 저장소로 구현한다(사진 버킷이 있을 때만, C). notification은 photo 저장소와 사진 카드를 직접 보지 않는다.
 *
 * <p>{@link OrphanCheckOutbox#claim}이 커밋된 <b>뒤</b>, 트랜잭션 밖에서 부른다. 구현은 지우기 전에 원본 키로 그 사진을 가리키는 카드가
 * 있는지 한 번 보고(카드는 원본·썸네일 두 키를 한 행에 가짐), 키마다 지우기 직전에 시계를 다시 읽어 {@code claimed.checkAt()}부터 {@code
 * stale-after}의 절반이 지났으면 지우지 않고 멈춘다(다른 작업자가 같은 줄을 다시 가져갈 수 있는 때가 오기 전에, #541 리뷰). 원본·썸네일 모두 오류 없이
 * 지웠거나 원래 없었으면 {@link Swept#DELETED}다. 저장소 실패는 예외다.
 */
public interface OrphanPhotoFiles {

  /** 한 줄의 처리 결과. */
  enum Swept {
    /** 카드가 없어 두 파일을 지웠다(원래 없던 키 포함). 줄을 끝낸다. */
    DELETED,
    /** 그 키를 가리키는 카드가 있어 지우지 않았다. 줄을 끝낸다. */
    KEPT,
    /** 절반 확인에 걸려 지우지 않고 멈췄다. 줄은 지우는 중으로 남아 {@code stale-after} 뒤 다시 꺼낸다. */
    STOPPED
  }

  Swept sweep(OrphanCheckOutbox.DueCheck claimed);
}
