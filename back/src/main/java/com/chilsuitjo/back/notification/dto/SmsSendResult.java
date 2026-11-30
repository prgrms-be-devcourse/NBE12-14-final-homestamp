package com.chilsuitjo.back.notification.dto;

/**
 * 업체 호출 결과(04 4-2).
 *
 * <ul>
 *   <li>{@code SENT}: 업체가 받았다. {@code providerMessageId}가 있다
 *   <li>{@code REJECTED}: 업체가 받지 않겠다고 답했다(최종 실패)
 *   <li>{@code RETRY}: 업체가 접수하지 않은 게 확실하다(연결 실패, 호출 한도, 요청 거절, 등록 실패처럼 업체에 남지 않은 문자). 나중에 다시 보낸다
 *   <li>{@code NOT_SENT}: {@code RETRY}와 같이 나중에 다시 보내지만, 요청이 업체로 나가지 않은 것까지 확실하다(연결 전 실패 등). 이 시도에
 *       센 하루 한도를 되돌린다(decisions 2026-11-29, 업체가 답한 거절·결과 모름은 되돌리지 않음)
 *   <li>{@code SUPPRESSED}: 운영 문자 범위 밖이라 업체를 부르지 않았다(#588). 다시 보내지 않고 줄·통지를 보내기 전 취소로 끝내며, 센 한도는
 *       되돌린다. 최종 실패가 아니라 다시 보내기·문자가 가지 않음·혼자 진행을 열지 않는다
 *   <li>{@code UNKNOWN}: 시간 제한 등으로 결과를 모른다. 보낸 것으로 보고 다시 보내지 않는다("자동으로 두 번 보내지 않는다")
 *   <li>{@code HELD}: 업체가 우리 쪽 키·서명·시각·권한·IP 설정 때문에 요청 전체를 받지 않았다. 받는 사람의 실패가 아니라서 포기하지 않고 마지막 간격으로
 *       계속 다시 보내며(포기 기준도 그때마다 옮김), 통지는 발송 요청됨 그대로다. 접수되지 않았으므로 그 시도의 한도는 {@code NOT_SENT}처럼
 *       되돌린다(#623 A 답, decisions 2026-11-29 되돌림 범위를 넓힘)
 * </ul>
 */
public record SmsSendResult(Outcome outcome, String providerMessageId) {

  public enum Outcome {
    SENT,
    REJECTED,
    RETRY,
    NOT_SENT,
    SUPPRESSED,
    UNKNOWN,
    HELD
  }

  public static SmsSendResult sent(String providerMessageId) {
    return new SmsSendResult(Outcome.SENT, providerMessageId);
  }

  public static SmsSendResult rejected() {
    return new SmsSendResult(Outcome.REJECTED, null);
  }

  public static SmsSendResult retry() {
    return new SmsSendResult(Outcome.RETRY, null);
  }

  public static SmsSendResult notSent() {
    return new SmsSendResult(Outcome.NOT_SENT, null);
  }

  public static SmsSendResult suppressed() {
    return new SmsSendResult(Outcome.SUPPRESSED, null);
  }

  public static SmsSendResult held() {
    return new SmsSendResult(Outcome.HELD, null);
  }

  public static SmsSendResult unknown() {
    return new SmsSendResult(Outcome.UNKNOWN, null);
  }
}
