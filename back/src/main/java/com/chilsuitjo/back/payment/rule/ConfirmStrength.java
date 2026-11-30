package com.chilsuitjo.back.payment.rule;

/** 지불 확인 강도(05 2-5). 보류·이견은 {@link PaymentResponse}로 따로 표시한다. */
public enum ConfirmStrength {
  ONE_SIDE,
  EVIDENCE,
  BOTH;

  /** 증빙 유무와 상대 확인 여부로 확인 강도를 정한다(05 2-5). */
  public static ConfirmStrength of(boolean hasEvidence, boolean acked) {
    if (acked) {
      return BOTH;
    }
    return hasEvidence ? EVIDENCE : ONE_SIDE;
  }
}
