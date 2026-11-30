package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** {@link ConnectionFollowUp}의 운영 구현. 두 자리는 {@link CounterpartReader}로 한 번 읽고 파티 id로 어느 쪽인지 고른다. */
@Service
@RequiredArgsConstructor
public class JpaConnectionFollowUp implements ConnectionFollowUp {

  private final CounterpartReader counterparts;
  private final InAppNotifier inApp;
  private final ActiveRecipients recipients;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean onConnected(UUID roomRecordId, UUID connectedPartyId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(connectedPartyId, "connectedPartyId");
    RoomParties parties = counterparts.read(roomRecordId, PartySide.LANDLORD);
    PartyFacts connected;
    PartyFacts inviter;
    if (connectedPartyId.equals(parties.mine().partyId())) {
      connected = parties.mine();
      inviter = parties.counterpart();
    } else if (connectedPartyId.equals(parties.counterpart().partyId())) {
      connected = parties.counterpart();
      inviter = parties.mine();
    } else {
      throw new IllegalArgumentException("그 호실의 자리가 아님");
    }
    if (connected.presence() != PartyPresence.CONNECTED) {
      // 연결을 flush한 뒤에 부르는 계약이다. 어기면 알림 없이 지나가지 않고 연결째 되돌린다
      throw new IllegalStateException("연결된 자리가 아님");
    }
    if (inviter.presence() != PartyPresence.CONNECTED || inviter.memberId() == null) {
      return false;
    }
    if (!recipients.holdActive(inviter.memberId())) {
      return false;
    }
    inApp.notify(
        InfoCommand.room(inviter.memberId(), roomRecordId, InAppTopic.COUNTERPART_CONNECTED));
    return true;
  }
}
