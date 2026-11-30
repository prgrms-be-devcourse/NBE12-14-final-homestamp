package com.chilsuitjo.back.notification.service;

/**
 * 운영 문자를 받을 수 있는 번호의 범위(#588). 문자 방식({@code app.sms.mode})이 {@code solapi}일 때만 범위({@code
 * app.sms.solapi.recipients})를 본다.
 *
 * <ul>
 *   <li>{@code team-only}: 허용 목록({@code app.sms.solapi.allowlist}, SSM SecureString, 번호 HMAC)의 번호만
 *       보낸다
 *   <li>{@code all}: 모두 보낸다
 * </ul>
 *
 * <p>{@code fake}·{@code disabled}는 업체를 부르지 않으므로 막지 않는다. 범위가 없거나 모르는 값이거나 {@code team-only}인데 목록이
 * 비었으면 앱이 시작하지 않는다({@link SmsModeGuard}). 범위 밖 번호는 업체를 부르지 않는다: 아웃박스 문자는 보내기 전 취소, 인증 문자는 인증번호를 만들기
 * 전에 거절한다. 로그·화면에 번호와 허용 목록을 남기지 않고 오류는 업체 실패와 같은 값({@code SMS_SEND_FAILED})이다. 다만 시범 기간에 번호를 아는
 * 사람은 결과로 목록에 있는지 짐작할 수 있다(일반 사용자에게 열지 않는 단계라 받아들임). 번호 HMAC 키({@code app.keys.phone-hmac})를 바꾸면
 * 목록도 새 키로 다시 만든다(안 하면 모두 막힘).
 */
public interface SmsRecipientScope {

  /** 이 번호로 업체를 불러도 되나. 번호를 정규화할 수 없으면 예외다(번호를 문구에 넣지 않음). */
  boolean allows(String phone);
}
