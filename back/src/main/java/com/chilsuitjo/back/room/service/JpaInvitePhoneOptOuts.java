package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;
import com.chilsuitjo.back.notification.service.InvitePhoneOptOuts;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.entity.RoomRecord;
import com.chilsuitjo.back.room.repository.PartyRepository;
import com.chilsuitjo.back.room.repository.RoomRecordRepository;
import com.chilsuitjo.back.room.rule.PartyStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link InvitePhoneOptOuts}의 room 구현(notification이 두고 room이 구현, #83 합의
 * 7238461899·7239210425·7253627349, decisions 2026-11-29 NOTI-8). 링크 그만 받기({@code links/stop})가 호실을
 * 잠근 뒤 부른다.
 *
 * <p>판단 순서(결과는 {@link InvitePhoneClearResult} Javadoc이 원본):
 *
 * <ol>
 *   <li>자리가 없거나 이 호실의 자리가 아님, 정산 완료 호실, 합류 전 기록 → {@code UNCHANGED}
 *   <li>초대됨·거절됨이 아닌 자리(연결됨·공유 중단·탈퇴 등), 초대 번호가 이미 비었음, 지금 초대 번호의 HMAC이 입력과 다름 → {@code UNCHANGED}
 *   <li>번호를 비운다. 거절됨 자리이거나 반대쪽(초대한 측) 자리가 탈퇴면 {@code CLEARED_QUIET}, 아니면 {@code CLEARED}
 * </ol>
 *
 * <p>자리 상태와 초대 회차는 바꾸지 않는다({@link Party#clearInvitePhoneForOptOut}). 거주 종료 호실은 막지 않는다(문자를 그만 받는 일은
 * 호실 단계와 상관없음, decisions 2026-11-19). 번호와 HMAC 값은 로그·예외 문구에 남기지 않는다.
 */
@Service
@RequiredArgsConstructor
public class JpaInvitePhoneOptOuts implements InvitePhoneOptOuts {

  private static final Pattern PHONE_HMAC = Pattern.compile("[0-9a-f]{64}");

  private final PartyRepository parties;
  private final RoomRecordRepository rooms;
  private final PhoneHmacs phoneHmacs;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public InvitePhoneClearResult clearInvitePhoneForOptOut(
      UUID roomRecordId, UUID partyId, String phoneHmac) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(partyId, "partyId");
    if (phoneHmac == null || !PHONE_HMAC.matcher(phoneHmac).matches()) {
      throw new IllegalArgumentException("번호 HMAC 형식이 아니에요");
    }
    Optional<Party> found =
        parties.findById(partyId).filter(party -> party.getRoomRecordId().equals(roomRecordId));
    if (found.isEmpty() || roomClosedToOptOut(roomRecordId)) {
      return InvitePhoneClearResult.UNCHANGED;
    }
    Party party = found.get();
    if (!clearable(party) || !samePhone(party, phoneHmac)) {
      return InvitePhoneClearResult.UNCHANGED;
    }
    party.clearInvitePhoneForOptOut();
    parties.flush();
    return quiet(party) ? InvitePhoneClearResult.CLEARED_QUIET : InvitePhoneClearResult.CLEARED;
  }

  /**
   * 정산 완료 호실·합류 전 기록은 번호를 비우지 않는다(링크 열람과 같은 기준, {@link RoomRecord#isSettled}·{@link
   * RoomRecord#isJoinedAway}).
   */
  private boolean roomClosedToOptOut(UUID roomRecordId) {
    return rooms
        .findById(roomRecordId)
        .map(room -> room.isSettled() || room.isJoinedAway())
        .orElse(true);
  }

  private static boolean clearable(Party party) {
    return (party.getStatus() == PartyStatus.INVITED || party.getStatus() == PartyStatus.REJECTED)
        && party.invitePhoneForSending().isPresent();
  }

  /** 지금 초대 번호의 HMAC이 입력과 같은지. 계산 실패(정규화할 수 없는 저장 번호 등)는 잡지 않고 올린다({@link PhoneHmacs}). */
  private boolean samePhone(Party party, String phoneHmac) {
    String current = phoneHmacs.phoneHmac(party.invitePhoneForSending().orElseThrow());
    return MessageDigest.isEqual(
        current.getBytes(StandardCharsets.US_ASCII), phoneHmac.getBytes(StandardCharsets.US_ASCII));
  }

  /** 상대에게 알릴 것이 없는 자리: 거절된 자리이거나 초대한 측(반대쪽 자리)이 탈퇴한 자리(#83 7238461899). */
  private boolean quiet(Party party) {
    if (party.getStatus() == PartyStatus.REJECTED) {
      return true;
    }
    return parties.findByRoomRecordId(party.getRoomRecordId()).stream()
        .filter(seat -> !seat.getId().equals(party.getId()))
        .anyMatch(seat -> seat.getStatus() == PartyStatus.WITHDRAWN);
  }
}
