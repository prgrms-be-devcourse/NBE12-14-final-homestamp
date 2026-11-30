package com.chilsuitjo.back.notification.service;

import java.time.Duration;
import java.time.Instant;

/**
 * 전체 신규 문자 보류(#623 전체 보류 계약). 보류 중에는 새 문자를 업체에 넘기지 않는다: 아웃박스 문자는 꺼내지 않고 대기로 두며, 인증 문자는 인증번호를 만들기 전에
 * 거절한다. 이미 업체를 부른 요청은 그 결과대로 처리하고, 이미 접수된 문자의 전달 결과 조회는 계속한다. 번호별 밤 보류·하루 한도(#500, {@link
 * SmsSendGate})와는 다르다.
 */
public interface SmsSendHold {

  /** 보류 중이면 참. 보류 상태를 읽지 못해도 참이다(모르는 채로 보내지 않음). */
  boolean isHeld();

  /**
   * {@code from}~{@code to} 사이 보류된 시간의 합. 보류 동안 꺼내지 않은 줄의 포기 기한을 그만큼 늦춘다(#639 A 리뷰: 보류 기간이 업체 장애
   * 기한을 쓰지 않게).
   *
   * <p>기본은 0이다(보류 저장소가 없는 구현). DB 구현은 보류 기록으로 센다.
   *
   * @throws RuntimeException 보류 기록을 읽지 못하면. 부르는 쪽은 모르면 포기하지 않는다
   */
  default Duration heldBetween(Instant from, Instant to) {
    return Duration.ZERO;
  }

  /**
   * 업체가 우리 운영 설정(키·서명·권한·IP) 때문에 요청을 받지 않았다({@code Refused(CONFIG)}, 아웃박스 {@code HELD}). 전체 보류를
   * 시작한다(이미 보류 중이면 그대로). 운영 문자 범위 밖 차단·결과 모름·그 밖 거절은 부르지 않는다. 기본은 아무것도 하지 않는다.
   */
  default void startForProviderConfig() {}

  /** 보류하지 않는 값. 보류 저장소 없이 만드는 테스트용이다. */
  SmsSendHold NEVER = () -> false;
}
