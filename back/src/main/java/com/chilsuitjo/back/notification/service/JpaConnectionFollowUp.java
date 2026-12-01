package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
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
 * {@link ConnectionFollowUp}의 운영 구현. 두 자리는 {@link CounterpartReader}로 한 번 읽고 파티 id로 어느 쪽인지 고른다.
 *
 * <p>돈 확인 요청(#471, 06 LINK-1e 둘째 줄, 03 1-4 "연결 전 상대" ②): 연결 전에 초대한 쪽이 남긴 지불·수리비 부담 안은 요청 없이 기록만 있다.
 * 연결하면 {@link MoneyAwaitingConfirm} 구현(payment·proposal)이 준 것 가운데 {@link WaitService#canAsk}가 허락하는
 * 것만 같은 트랜잭션에서 연다. 받는 사람은 방금 연결한 회원이고 첫 통지는 다른 요청 문자처럼 모으기({@code notice.collect}) 뒤에 나가서, 그사이 확인
 * 목록을 보면 {@code requests/shown}이 열람으로 적는다. 연결한 측이 그 기록을 보게 됐으니 공개 시각({@code markShown})도 이때 채운다. 다만
 * 초대한 쪽이 공유를 그만둔 동안이면 그 뒤 기록은 아직 보이지 않으므로 채우지 않는다(요청도 {@code canAsk}가 막음). 초대한 쪽이 탈퇴했으면 열지 않는다(03
 * L).
 */
@Service
@RequiredArgsConstructor
public class JpaConnectionFollowUp implements ConnectionFollowUp {

  private final CounterpartReader counterparts;
  private final InAppNotifier inApp;
  private final ActiveRecipients recipients;
  private final List<MoneyAwaitingConfirm> money;
  private final WaitService waits;
  private final ActionRequestContext requestContext;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean onConnected(UUID roomRecordId, UUID connectedPartyId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(connectedPartyId, "connectedPartyId");
    RoomParties parties = counterparts.read(roomRecordId, PartySide.LANDLORD);
    PartyFacts connected;
    PartyFacts inviter;
    PartySide connectedSide;
    if (connectedPartyId.equals(parties.mine().partyId())) {
      connected = parties.mine();
      inviter = parties.counterpart();
      connectedSide = PartySide.LANDLORD;
    } else if (connectedPartyId.equals(parties.counterpart().partyId())) {
      connected = parties.counterpart();
      inviter = parties.mine();
      connectedSide = PartySide.TENANT;
    } else {
      throw new IllegalArgumentException("그 호실의 자리가 아님");
    }
    if (connected.presence() != PartyPresence.CONNECTED) {
      // 연결을 flush한 뒤에 부르는 계약이다. 어기면 알림 없이 지나가지 않고 연결째 되돌린다
      throw new IllegalStateException("연결된 자리가 아님");
    }
    openMoneyRequests(roomRecordId, connectedSide, inviter);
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

  /** 연결한 측이 받을 돈 확인 요청을 열고, 보이게 된 돈 기록의 공개 시각을 채운다. */
  private void openMoneyRequests(UUID roomRecordId, PartySide connectedSide, PartyFacts inviter) {
    if (inviter.withdrawn()) {
      return;
    }
    for (MoneyAwaitingConfirm port : money) {
      for (MoneyAwaiting item : port.of(roomRecordId, connectedSide, null)) {
        if (item.requestedBySide() == connectedSide
            || !waits.canAsk(roomRecordId, item.kind(), item.requestedBySide())) {
          continue;
        }
        waits.open(
            new OpenRequestCommand(
                roomRecordId, item.kind(), item.target(), item.requestedBySide()));
      }
    }
    RoomParties seen = counterparts.read(roomRecordId, connectedSide);
    if (seen.counterpartSharingStoppedApplies()) {
      return;
    }
    java.time.Instant at = requestContext.at();
    for (MoneyAwaitingConfirm port : money) {
      port.markShown(roomRecordId, connectedSide, at);
    }
  }
}
