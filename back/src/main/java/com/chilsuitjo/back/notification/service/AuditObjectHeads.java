package com.chilsuitjo.back.notification.service;

/**
 * 운영 버킷의 삭제 기록 파일 하나의 머리(본문 없이 체크섬·버전)를 읽는다(#775 8번 412 운영 확인, {@link AuditWriteConfirmCommand}). 웹
 * 역할에는 읽기 권한이 없어서 이 읽기는 운영자가 명령에 넘긴 확인 전용 역할의 짧은 자격 증명으로만 한다.
 */
public interface AuditObjectHeads {

  enum Status {
    FOUND,
    NOT_FOUND,
    /** 권한 없음·장애 등으로 읽지 못함. */
    UNREADABLE
  }

  /**
   * @param checksumSha256 객체의 {@code ChecksumSHA256}(base64). 없으면 {@code null}
   * @param fullObject 체크섬 종류가 전체 객체({@code FULL_OBJECT})인가. 멀티파트 합성 체크섬이면 거짓
   * @param versionId 객체 버전(없으면 {@code null})
   * @param error 읽지 못했을 때 오류 종류(클래스 이름·상태 코드만)
   */
  record Head(
      Status status, String checksumSha256, boolean fullObject, String versionId, String error) {

    public static Head notFound() {
      return new Head(Status.NOT_FOUND, null, false, null, null);
    }

    public static Head unreadable(String error) {
      return new Head(Status.UNREADABLE, null, false, null, error);
    }
  }

  Head head(String key);
}
