package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link RoomEndNotices}의 운영 구현. 두 자리는 {@link CounterpartReader}로 한 번 읽는다({@code
 * JpaSharingNotices}와 같은 받는 사람 규칙).
 */
@Service
@RequiredArgsConstructor
public class JpaRoomEndNotices implements RoomEndNotices {

  private final CounterpartReader counterparts;
  private final InAppNotifier inApp;
  private final ActiveRecipients recipients;

  /** 같은 호실의 거주 종료 안내는 회원마다 한 줄이다(거주 종료는 호실마다 한 번이지만 다시 불려도 늘지 않게). */
  static String onceKey(UUID roomRecordId) {
    return InAppTopic.RESIDENCE_ENDED.name() + ":" + roomRecordId;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public int residenceEnded(UUID roomRecordId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    RoomParties parties = counterparts.read(roomRecordId, PartySide.LANDLORD);
    int sent = 0;
    for (PartyFacts to : List.of(parties.mine(), parties.counterpart())) {
      // 연결된 회원(공유 중단 포함)이고 지금 활동 중이면 남긴다
      if (to.presence() != PartyPresence.CONNECTED || to.memberId() == null) {
        continue;
      }
      if (!recipients.holdActive(to.memberId())) {
        continue;
      }
      if (inApp.notifyOnce(
          InfoCommand.room(to.memberId(), roomRecordId, InAppTopic.RESIDENCE_ENDED),
          onceKey(roomRecordId))) {
        sent++;
      }
    }
    return sent;
  }
}
