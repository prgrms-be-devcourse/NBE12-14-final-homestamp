package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.dto.SentRequest;
import com.chilsuitjo.back.notification.dto.SentRequestView;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeResendState.Block;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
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

  private static final Set<NoticeKind> RESENDABLE_KINDS =
      EnumSet.of(NoticeKind.REQUEST, NoticeKind.RENOTIFY, NoticeKind.INVITE);

  private final RoomGateReader gates;
  private final CounterpartReader counterparts;
  private final NoticeStatusQuery query;
  private final NoticeRepository notices;
  private final NoticeResendEligibility resendEligibility;

  public SentRequestService(
      RoomGateReader gates,
      CounterpartReader counterparts,
      NoticeStatusQuery query,
      NoticeRepository notices,
      NoticeResendEligibility resendEligibility) {
    this.gates = gates;
    this.counterparts = counterparts;
    this.query = query;
    this.notices = notices;
    this.resendEligibility = resendEligibility;
  }

  // 당사자·공유 중단·통지를 한 스냅샷으로 읽어, 사이에 낀 공유 중단 뒤의 열람·답이 섞이지 않게 한다
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<SentRequestView> list(UUID roomRecordId, UUID memberId) {
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    RoomParties parties = counterparts.read(roomRecordId, gate.side());
    if (parties.mySharingStoppedApplies() || parties.counterpartSharingStoppedApplies()) {
      return List.of();
    }
    return query.sentBy(roomRecordId, gate.side()).stream()
        .map(sent -> SentRequestView.of(sent, resendable(sent)))
        .toList();
  }

  /**
   * [다시 보내기]를 띄울 통지. 기다리는 요청의 최종 실패한 문자(요청·재통지·초대) 가운데 마지막 것을 실행과 같은 판단({@link
   * NoticeResendEligibility})으로 본다. 뒤에 만든 문자가 있거나 이미 다시 보냈으면 그 판단이 거른다. 초대 문자는 이력({@code history})에
   * 없지만 다시 보낼 수 있어 통지 표에서 직접 찾는다.
   */
  private UUID resendable(SentRequest sent) {
    if (sent.request().status() != RequestStatus.WAITING) {
      return null;
    }
    return notices
        .findByRequest(
            sent.requestId(), RESENDABLE_KINDS, NoticeChannel.SMS, Set.of(NoticeStatus.FAILED))
        .stream()
        .findFirst()
        .filter(n -> resendEligibility.check(n) == Block.NONE)
        .map(Notice::getId)
        .orElse(null);
  }
}
