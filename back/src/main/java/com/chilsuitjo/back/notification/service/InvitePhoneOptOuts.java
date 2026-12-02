package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.InviteSeat;
import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;
import java.util.List;
import java.util.UUID;

/**
 * 수신 거부(링크 그만 받기 {@code links/stop}, NOTI-8, 03 K)로 그 번호의 초대 번호를 비우는 포트(#83 Q1). notification이 두고
 * room이 구현한다({@link RecipientDirectory}와 같은 방향). 합의: #83 7238461899·7239210425·7253627349.
 *
 * <p>입력은 번호 원문이 아니라 {@link PhoneHmacs} 값이다. room은 지금 {@code invite_phone}의 HMAC을 {@link
 * PhoneHmacs}로 계산해 입력과 비교한다. <b>자리 상태는 바꾸지 않는다</b>(decisions 2026-11-25). {@code OPT_OUT} 행동·알림·혼자
 * 진행 이유는 결과를 보고 D가 남긴다: {@link InvitePhoneClearResult#CLEARED}면 셋 다, {@link
 * InvitePhoneClearResult#CLEARED_QUIET}면 {@code OPT_OUT} 행동만(#83 7238461899), {@link
 * InvitePhoneClearResult#UNCHANGED}면 아무것도 남기지 않는다.
 *
 * <p>잠금 순서: 부르는 쪽은 호실(pipeline) → 링크 → 번호 잠금({@link VerifiedPhoneOwners}) → 이 포트 순으로 잡는다. 값은 로그·예외
 * 문구에 남기지 않는다.
 */
public interface InvitePhoneOptOuts {

  /**
   * 부르는 쪽 트랜잭션({@code MANDATORY})에서, 호실을 잠근 뒤 그 자리의 초대 번호가 이 번호면 비운다. 링크 자리에도, {@link
   * #otherInviteSeats}가 돌려준 다른 호실 자리를 호실마다 따로 비울 때도 쓴다(#754). 다른 호실 자리면 부르는 쪽이 그 호실을 잠근다.
   *
   * @param roomRecordId 호실 기록. 자리가 이 호실의 자리가 아니면 {@link InvitePhoneClearResult#UNCHANGED}
   * @param partyId 링크가 가리키는 자리
   * @param phoneHmac 링크의 {@code phone_hmac}({@link PhoneHmacs} 값, 소문자 hex 64자). 아니면 {@code
   *     IllegalArgumentException}(서버 버그)
   * @return 무엇을 했는지. 트랜잭션 밖이면 {@code IllegalTransactionStateException}
   */
  InvitePhoneClearResult clearInvitePhoneForOptOut(
      UUID roomRecordId, UUID partyId, String phoneHmac);

  /**
   * 그만 받기를 누른 링크의 자리와 <b>같은 번호로 초대된 다른 자리</b>를 찾는다(#754 Q1 (가)). 다른 호실은 여기서 잠그거나 바꾸지 않는다. 부르는 쪽이 커밋
   * 뒤 호실마다 따로(한 트랜잭션에 호실 하나, #754 Q4 (b)) 그 호실을 잠그고 {@link #clearInvitePhoneForOptOut}에 (호실, 자리, 같은
   * {@code phoneHmac})으로 넘겨 다시 확인하고 비운다. 그사이 자리 상태나 번호가 바뀌었으면 그 호출이 {@link
   * InvitePhoneClearResult#UNCHANGED}다.
   *
   * <p><b>부르는 순서</b>: {@code links/stop}의 같은 트랜잭션에서, 링크 자리의 {@link #clearInvitePhoneForOptOut}보다
   * <b>먼저</b> 부른다. 번호 원문은 링크 자리의 지금 초대 번호에서만 얻을 수 있고, 그 호출이 번호를 비우기 때문이다.
   *
   * <p>돌려주는 자리: 초대됨·거절됨이고 지금 초대 번호의 HMAC이 입력과 같으며, 정산 완료·합류 전 호실이 아닌 자리. 링크의 자리는 빼고 호실 ID 순이다. 링크
   * 자리가 이 호실의 자리가 아니거나 그 자리의 지금 초대 번호가 입력과 다르거나 비었으면(번호를 고친 뒤의 옛 링크 등, #754 Q3 (a)) 빈 목록이다. 회원 번호는
   * 여기 오지 않는다(번호 잠금 회원이면 부르는 쪽이 그만 받기 자체를 하지 않음).
   *
   * @param roomRecordId 링크의 호실
   * @param partyId 링크가 가리키는 자리
   * @param phoneHmac 링크의 {@code phone_hmac}(소문자 hex 64자). 아니면 {@code IllegalArgumentException}(서버
   *     버그)
   * @return 다른 자리. 없으면 빈 목록. 트랜잭션 밖이면 {@code IllegalTransactionStateException}
   */
  List<InviteSeat> otherInviteSeats(UUID roomRecordId, UUID partyId, String phoneHmac);
}
