package com.chilsuitjo.back.notification.service;

import java.util.UUID;

/**
 * 수신 거부(링크 그만 받기 {@code links/stop}, NOTI-8, 03 K)로 그 번호의 초대 번호를 비우는 포트(#83 Q1). notification이 두고
 * room이 구현한다({@link RecipientDirectory}와 같은 방향). 합의: #83 7238461899·7239210425·7253627349.
 *
 * <p>입력은 번호 원문이 아니라 {@link PhoneHmacs} 값이다. room은 지금 {@code invite_phone}의 HMAC을 {@link
 * PhoneHmacs}로 계산해 입력과 비교한다. <b>자리 상태는 바꾸지 않는다</b>(decisions 2026-11-25). {@code OPT_OUT} 행동·알림·혼자
 * 진행 이유는 결과를 보고 D가 남긴다: {@link Result#CLEARED}면 셋 다, {@link Result#CLEARED_QUIET}면 {@code OPT_OUT}
 * 행동만(#83 7238461899), {@link Result#UNCHANGED}면 아무것도 남기지 않는다.
 *
 * <p>잠금 순서: 부르는 쪽은 호실(pipeline) → 링크 → 번호 잠금({@link VerifiedPhoneOwners}) → 이 포트 순으로 잡는다. 값은 로그·예외
 * 문구에 남기지 않는다.
 */
public interface InvitePhoneOptOuts {

  /**
   * 부르는 쪽 트랜잭션({@code MANDATORY})에서, 호실을 잠근 뒤 그 자리의 초대 번호가 이 번호면 비운다.
   *
   * @param roomRecordId 호실 기록. 자리가 이 호실의 자리가 아니면 {@link Result#UNCHANGED}
   * @param partyId 링크가 가리키는 자리
   * @param phoneHmac 링크의 {@code phone_hmac}({@link PhoneHmacs} 값, 소문자 hex 64자). 아니면 {@code
   *     IllegalArgumentException}(서버 버그)
   * @return 무엇을 했는지. 트랜잭션 밖이면 {@code IllegalTransactionStateException}
   */
  Result clearInvitePhoneForOptOut(UUID roomRecordId, UUID partyId, String phoneHmac);

  /** 초대 번호를 비운 결과. */
  enum Result {
    /** 초대됨({@code INVITED}) 자리이고 번호가 같아 비웠다(옛 {@code REINVITED} 링크라도 번호가 같으면 여기). */
    CLEARED,
    /** 번호가 같아 비웠지만, 거절된 자리이거나 초대한 회원이 탈퇴한 자리라 상대에게 알릴 것이 없다. */
    CLEARED_QUIET,
    /** 비우지 않았다: 번호가 다름·이미 비움·연결되거나 탈퇴한 자리, 합류 전 기록, 정산 완료 호실. */
    UNCHANGED
  }
}
