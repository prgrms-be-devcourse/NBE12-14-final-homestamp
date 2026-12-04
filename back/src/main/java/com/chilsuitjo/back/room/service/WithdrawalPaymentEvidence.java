package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.global.common.PartySide;
import java.time.Instant;
import java.util.UUID;

/** 탈퇴자가 올린 지불 증빙 사진의 파일만 지우는 KEEP-4b 포트. photo가 구현한다. */
public interface WithdrawalPaymentEvidence {

  /**
   * 탈퇴 뒤에도 남는 공동 호실을 잠근 상태에서, 탈퇴 트랜잭션 안에서 부른다. 지우지 않은 사진에 탈퇴 시각과 이유를 남기고 원본과 썸네일의 삭제와 삭제 감사({@code
   * PHOTO_FILE}, {@code AUDIT_WRITE})를 같은 트랜잭션에 남긴다. 이미 지운 사진의 시각과 이유는 보존하고 기록도 남기지 않는다.
   *
   * @param roomRecordId 잠근 공동 호실
   * @param withdrawerSide 탈퇴하는 측
   * @param at 호실을 잠근 뒤 정한 탈퇴 시각(회원의 withdrawn_at과 같은 값)
   */
  void eraseOnWithdrawal(UUID roomRecordId, PartySide withdrawerSide, Instant at);
}
