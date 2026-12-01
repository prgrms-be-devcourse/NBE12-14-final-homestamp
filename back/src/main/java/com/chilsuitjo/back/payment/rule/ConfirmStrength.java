package com.chilsuitjo.back.payment.rule;

/** 지불 확인 강도(05 2-5). 보류·이견은 {@link PaymentResponse}로 따로 표시한다. */
public enum ConfirmStrength {
  ONE_SIDE,
  EVIDENCE,
  BOTH;

  /**
   * 증빙 유무와 상대 확인 여부로 정한 확인 강도(05 2-5): 상대가 맞아요를 눌렀으면 양측 확인, 아니면 증빙이 있으면 증빙, 없으면 한쪽 기록. 지불을 남길 때와
   * 맞아요를 받을 때({@code Payment}), 수리 건 상세가 보이는 사진·응답으로 보일 때 같이 쓴다.
   *
   * @param hasEvidence 증빙 사진이 있는지
   * @param acked 상대가 맞아요를 눌렀는지
   */
  public static ConfirmStrength of(boolean hasEvidence, boolean acked) {
    if (acked) {
      return BOTH;
    }
    return hasEvidence ? EVIDENCE : ONE_SIDE;
  }
}
