package com.chilsuitjo.back.notification.rule;

/** 아웃박스 작업 종류(05 {@code outbox.kind}). 이 작업자는 {@code SMS}만 꺼낸다. */
public enum OutboxKind {
  SMS,
  S3_DELETE,
  AUDIT_WRITE,
  ORPHAN_CHECK,
  /** 수신 거부한 번호로 초대된 다른 호실 자리 하나의 번호 비우기(#754). 작업자는 link의 {@code OptOutSeatWorker}. */
  OPT_OUT_SEAT
}
