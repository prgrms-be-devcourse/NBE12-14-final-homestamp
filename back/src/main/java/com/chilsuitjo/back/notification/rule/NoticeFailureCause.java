package com.chilsuitjo.back.notification.rule;

/**
 * 최종 실패한 문자 통지의 원인 가운데 받는 사람 탓이 아닌 것(05 {@code notice.failure_cause}, #588 A·D 합의). 받는 사람 탓이거나 원인을
 * 모르는 실패는 원인이 없다(null, 지금까지와 같음).
 *
 * <p>나누는 기준은 "안 갔다는 근거(공식 묶음 문장)와 우리 탓이라는 근거가 둘 다 있을 때만"이다. 업체 결과 코드를 이 값으로 바꾸는 것은 업체 구현({@code
 * SolapiSmsGateway})이 한다.
 */
public enum NoticeFailureCause {
  /**
   * 우리 쪽 원인(발신번호·계정·잔액·업체 서버)으로 확인된 실패. 문자가 가지 않음(03 1-1 ⑤)의 근거가 아니고, 이 통지가 첫 다시 보내기라면 한 번 더 다시 보낼
   * 수 있다(묶음 전체 두 번까지).
   */
  OPERATIONAL,
  /** 우리 쪽 원인으로 읽히지만 공식 근거로 확인되지 않은 실패. ⑤의 근거만 아니고 다시 보내기 횟수는 그대로다. */
  OPERATIONAL_SUSPECTED
}
