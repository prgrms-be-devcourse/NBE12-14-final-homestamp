package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.dto.SentRequestView;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 보낸 쪽 통지 상태 목록(06 NOTI-4a·4b, 4-9 {@code GET /api/rooms/{id}/sent-requests}, #536). 그 호실 당사자만 보고,
 * 보는 사람 측이 요청한 응답 요청만 준다(받는 쪽에는 통지 상태가 보이지 않음). 당사자가 아니면 {@code NOT_FOUND}.
 *
 * <p>공유 중단 제한이 살아 있는 호실(어느 쪽이 그만뒀든)에는 빈 목록을 준다. 지금 값에는 그만둔 뒤의 열람·답·취소가 들어 있어 03 3-1·불변식 18을 어긴다. 그
 * 시각의 상태는 #370 B-4 창구가 들어온 뒤 준다.
 */
@Service
public class SentRequestService {

  private final RoomGateReader gates;
  private final CounterpartReader counterparts;
  private final NoticeStatusQuery query;

  public SentRequestService(
      RoomGateReader gates, CounterpartReader counterparts, NoticeStatusQuery query) {
    this.gates = gates;
    this.counterparts = counterparts;
    this.query = query;
  }

  // 당사자·공유 중단·통지를 한 스냅샷으로 읽어, 사이에 낀 공유 중단 뒤의 열람·답이 섞이지 않게 한다
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<SentRequestView> list(UUID roomRecordId, UUID memberId) {
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    RoomParties parties = counterparts.read(roomRecordId, gate.side());
    if (parties.mySharingStoppedApplies() || parties.counterpartSharingStoppedApplies()) {
      return List.of();
    }
    return query.sentBy(roomRecordId, gate.side()).stream().map(SentRequestView::of).toList();
  }
}
