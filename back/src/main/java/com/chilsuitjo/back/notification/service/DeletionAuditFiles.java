package com.chilsuitjo.back.notification.service;

/**
 * 삭제 기록 파일을 운영 버킷 {@code audit/deletions/}에 새로 만든다(#775 8번, 04 8장). {@link AuditWriteWorker}가 트랜잭션
 * 밖에서 부른다. 운영 버킷 이름({@code app.audit-write.bucket})과 S3가 있을 때만 구현이 있다.
 *
 * <p>덮어쓰지 않는다: 같은 키가 이미 있으면 쓰지 않고 {@link Result#ALREADY_EXISTS}를 돌려준다(조건부 쓰기 {@code If-None-Match:
 * *}의 412). 이것은 "그 키에 파일이 있다"는 뜻일 뿐 같은 내용이라는 증거가 아니다. 읽기·지우기는 하지 않는다(웹 역할은 이 경로에 쓰기만, 04 12-1). 그
 * 밖의 실패는 예외를 던진다(다시 시도).
 */
public interface DeletionAuditFiles {

  enum Result {
    /** 새로 만들었다. */
    CREATED,
    /** 같은 키의 파일이 이미 있어 쓰지 않았다. 내용이 같은지는 모른다. */
    ALREADY_EXISTS
  }

  Result create(String key, byte[] body);
}
