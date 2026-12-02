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

/** {@link SharingNotices}의 운영 구현. 두 자리는 {@link CounterpartReader}로 한 번 읽고 파티 id로 어느 쪽인지 고른다. */
@Service
@RequiredArgsConstructor
public class JpaSharingNotices implements SharingNotices {

  private final CounterpartReader counterparts;
  private final InAppNotifier inApp;
  private final ActiveRecipients recipients;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public int sharingStopped(UUID roomRecordId, UUID stoppedPartyId) {
    Seats seats = seats(roomRecordId, stoppedPartyId);
    if (seats.actor().sharingStoppedAt() == null) {
      // 그만둔 자리를 flush한 뒤에 부르는 계약이다. 어기면 알림 없이 지나가지 않고 그만두기째 되돌린다
      throw new IllegalStateException("공유 중단 자리가 아님");
    }
    int sent = 0;
    if (notify(seats.actor(), roomRecordId, InAppTopic.SHARING_STOPPED)) {
      sent++;
    }
    if (notify(seats.other(), roomRecordId, InAppTopic.COUNTERPART_SHARING_STOPPED)) {
      sent++;
    }
    return sent;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean sharingResumed(UUID roomRecordId, UUID resumedPartyId) {
    Seats seats = seats(roomRecordId, resumedPartyId);
    if (seats.actor().presence() != PartyPresence.CONNECTED
        || seats.actor().sharingStoppedAt() != null) {
      throw new IllegalStateException("다시 공유한 자리가 아님");
    }
    return notify(seats.other(), roomRecordId, InAppTopic.COUNTERPART_SHARING_RESUMED);
  }

  /** 연결된 회원(공유 중단 포함)이고 지금 활동 중이면 남긴다. */
  private boolean notify(PartyFacts to, UUID roomRecordId, InAppTopic topic) {
    if (to.presence() != PartyPresence.CONNECTED || to.memberId() == null) {
      return false;
    }
    if (!recipients.holdActive(to.memberId())) {
      return false;
    }
    inApp.notify(InfoCommand.room(to.memberId(), roomRecordId, topic));
    return true;
  }

  private Seats seats(UUID roomRecordId, UUID actorPartyId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(actorPartyId, "actorPartyId");
    RoomParties parties = counterparts.read(roomRecordId, PartySide.LANDLORD);
    if (actorPartyId.equals(parties.mine().partyId())) {
      return new Seats(parties.mine(), parties.counterpart());
    }
    if (actorPartyId.equals(parties.counterpart().partyId())) {
      return new Seats(parties.counterpart(), parties.mine());
    }
    throw new IllegalArgumentException("그 호실의 자리가 아님");
  }

  /** 행동한 자리와 그 상대 자리. */
  private record Seats(PartyFacts actor, PartyFacts other) {}
}
