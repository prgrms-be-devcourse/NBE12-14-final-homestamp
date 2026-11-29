package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.member.service.MemberQueryService;
import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.service.RecipientDirectory;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.repository.PartyRepository;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link RecipientDirectory}의 실제 구현(notification이 두고 room이 구현, decisions 2026-11-26, #100·#163).
 * 자리는 {@code state.party}에서, 회원 번호는 member의 인증 번호 조회({@code MemberQueryService.verifiedPhone})로
 * 읽는다. 읽기만 한다.
 *
 * <p>문자 방식({@code app.sms.mode})과 상관없이 켜진다(decisions 2026-11-29 NOTI-8, #83 (ㄱ)). 번호를 읽는 것과 문자를 보내는
 * 것은 다른 일이다: 초대 링크 발급은 {@code disabled}에서도 초대 번호를 읽어 HMAC을 만들고, 보내지 않는 것은 아웃박스 작업자({@code
 * disabled}에서 받는 사람을 읽지 않고 줄을 끝냄)와 {@code DisabledSmsGateway}가 지킨다.
 *
 * <p>번호는 저장하거나 로그·예외 문구에 남기지 않는다(04 "개인정보 로그"). 예외 문구에는 자리 ID만 넣는다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class JpaRecipientDirectory implements RecipientDirectory {

  private final PartyRepository parties;
  private final MemberQueryService members;

  /** 회원의 인증 번호. 탈퇴했거나 인증이 풀렸으면 빈 값. */
  @Override
  public Optional<String> phoneOfMember(UUID memberId) {
    return members.verifiedPhone(memberId);
  }

  /**
   * 받을 자리의 지금 상태(#100 합의 다섯 결과). 자리가 없거나 연결된 자리에 회원이 없으면 판정할 수 없는 모순이라 예외를 그대로 올린다({@link
   * RecipientDirectory#resolve}).
   */
  @Override
  public Recipient resolve(UUID partyId) {
    Objects.requireNonNull(partyId, "partyId");
    Party party =
        parties
            .findById(partyId)
            .orElseThrow(() -> new IllegalStateException("통지를 받을 자리가 없어요: " + partyId));
    return switch (party.getStatus()) {
      case CONNECTED, SHARING_STOPPED -> member(party);
      case INVITED ->
          party
              .invitePhoneForSending()
              .<Recipient>map(Recipient.Invitee::new)
              .orElseGet(Recipient.InviteeWithoutPhone::new);
      case EMPTY, NUMBER_ONLY, REJECTED, WITHDRAWN -> new Recipient.Unavailable();
    };
  }

  private Recipient member(Party party) {
    UUID memberId = party.getMemberId();
    if (memberId == null) {
      throw new IllegalStateException("연결된 자리에 회원이 없어요: " + party.getId());
    }
    return members
        .verifiedPhone(memberId)
        .filter(phone -> !phone.isBlank())
        .<Recipient>map(phone -> new Recipient.VerifiedMember(memberId, phone))
        .orElseGet(() -> new Recipient.UnverifiedMember(memberId));
  }
}
