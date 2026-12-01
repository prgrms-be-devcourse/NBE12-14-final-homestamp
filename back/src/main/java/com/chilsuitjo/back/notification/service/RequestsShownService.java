package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.RequestsShown;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeKind;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 확인 카드 목록을 화면이 실제로 그렸다(06 4-1 {@code POST /api/rooms/{id}/requests/shown}, #471 D 7298489161·A
 * 7298781185, #678 A 7298780547). 사람이 그 요청들을 본 화면 사실이라 그 요청의 통지를 열람(첫 통지가 닿음)으로 적는다. 서버가 보는 "기록이
 * 상대에게 보이게 된 시각" ({@code first_shown_at}, C {@code markShown})과는 다르고 합치지 않는다.
 *
 * <p>대상은 {@code requestIds} 가운데 이 호실에서 받는 사람이 나이고(내 쪽이 요청하지 않음) 아직 열린(기다림·미확인) 요청뿐이다. 서버는 이 밖으로 넓히지
 * 않는다(같은 묶음이라도 화면이 그리지 않은 요청은 열람이 아님). 닫혔거나 내 것이 아닌 요청은 조용히 건너뛴다(있는지 드러내지 않음).
 *
 * <ul>
 *   <li>서비스 안 알림: 그 요청의 아직 안 연 통지(요청·재통지 종류 모두, 내 자리)를 열람으로 바꾸고 {@link NoticeWaitStart#reached}로
 *       넘긴다. 기다림은 시작하거나 더 이른 시각으로만 당기고(이미 문자가 먼저 닿았으면 그 시각 그대로), 재통지는 미확인 기한이 없을 때만 적는다. 그래서 다시 불러도
 *       바뀌지 않는다
 *   <li>모은 문자({@code openedNoticeId}가 있을 때만): 그 통지는 열기({@link MemberNoticeOpenService})와 같은 기준이어야
 *       한다(회원 문자, 이 호실, 받는 자리의 지금 회원이 나, 묶음 ID 있음). 아니면 {@code NOT_FOUND}이고 아무것도 적지 않는다. 그 문자에 담긴
 *       같은 받는 자리의 문자 통지 가운데 요청이 위 대상이고 보낸({@code SENT}·{@code DELIVERED}) 뒤인 것만 열람이다(03 K "모은 문자의
 *       링크를 열어 그 문자에 담긴 요청 목록을 보여 주면 그 문자의 통지가 모두 열람"). 실패·취소·보내기 전 통지는 바꾸지 않는다
 * </ul>
 *
 * <p>아직 나가지 않은 첫 요청 문자(모으기 {@code notice.collect}로 미뤄진 것)는, 그 요청의 서비스 안 알림을 이미 본 뒤면 보내기 전 취소로 끝낸다
 * ({@link SeenSmsCancellation}, #471 7298952277 2번). 이미 본 요청을 문자로 또 알리지 않는다. 기다림 시작은 알림 열람 시각 그대로다.
 *
 * <p>잠금은 다른 열람과 같다(호실 → 통지 ID 순서 → 요청, 09 3장 "잠금"). 열람 시각은 이 요청을 받은 시각이다.
 */
@Service
public class RequestsShownService {

  /** 한 번에 받는 요청 수. 모은 문자는 20건까지이고 확인 목록도 이보다 길게 한 번에 그리지 않는다(호실을 잠근 채 끝없이 읽지 않게). */
  static final int MAX_REQUESTS = 100;

  private static final Set<NoticeKind> RESPONSE_KINDS =
      EnumSet.of(NoticeKind.REQUEST, NoticeKind.RENOTIFY);

  private final NoticeRepository notices;
  private final ResponseRequestRepository requests;
  private final RoomGateReader rooms;
  private final CounterpartReader counterparts;
  private final MemberNoticeOpenService opens;
  private final NoticeWaitStart waitStart;
  private final Clock clock;
  private final SeenSmsCancellation unsentCancel;
  @PersistenceContext private EntityManager entityManager;

  public RequestsShownService(
      NoticeRepository notices,
      ResponseRequestRepository requests,
      RoomGateReader rooms,
      CounterpartReader counterparts,
      MemberNoticeOpenService opens,
      NoticeWaitStart waitStart,
      Clock clock,
      SeenSmsCancellation unsentCancel) {
    this.notices = notices;
    this.requests = requests;
    this.rooms = rooms;
    this.counterparts = counterparts;
    this.opens = opens;
    this.waitStart = waitStart;
    this.clock = clock;
    this.unsentCancel = unsentCancel;
  }

  @Transactional
  public RequestsShown.Result shown(UUID roomRecordId, UUID memberId, RequestsShown body) {
    List<UUID> ids = body.requestIds() == null ? List.of() : body.requestIds();
    if (ids.size() > MAX_REQUESTS) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    RoomGate gate = rooms.lockAndRead(roomRecordId, Actor.member(memberId));
    UUID myParty = counterparts.read(roomRecordId, gate.side()).mine().partyId();
    Notice opened = null;
    if (body.openedNoticeId() != null) {
      opened =
          notices
              .findById(body.openedNoticeId())
              .filter(n -> roomRecordId.equals(n.getRoomRecordId()))
              .filter(n -> n.getBatchLeadId() != null)
              .filter(n -> n.getRecipientPartyId().equals(myParty))
              .filter(n -> opens.opens(n, memberId))
              .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }
    Map<UUID, ResponseRequest> shown = new LinkedHashMap<>();
    for (UUID id : ids) {
      if (id == null || shown.containsKey(id)) {
        continue;
      }
      requests
          .findById(id)
          .filter(r -> roomRecordId.equals(r.getRoomRecordId()))
          .filter(r -> r.getRequestedBySide() != gate.side())
          .filter(ResponseRequest::isOpen)
          .ifPresent(r -> shown.put(id, r));
    }
    if (shown.isEmpty() || myParty == null) {
      return new RequestsShown.Result(0);
    }
    Set<UUID> candidates = new HashSet<>();
    for (UUID requestId : shown.keySet()) {
      notices
          .findByRequest(
              requestId, RESPONSE_KINDS, NoticeChannel.IN_APP, EnumSet.of(NoticeStatus.REQUESTED))
          .stream()
          .filter(n -> myParty.equals(n.getRecipientPartyId()))
          .forEach(n -> candidates.add(n.getId()));
    }
    if (opened != null) {
      candidates.addAll(notices.findBatchMemberIds(opened.getBatchLeadId(), myParty));
      // 연 통지(문자)는 호실을 잠그지 않는 작업자·전달 결과 조회도 바꾼다. 읽어 둔 채 잠그면 잠금이 그 값을 다시 읽지 않고 version만 맞춰 보다가
      // 그 사이 바뀌었으면 409가 되므로 떼어 내고 잠그며 새로 읽는다(서비스 안 알림은 호실을 잠근 길만 바꿔 이미 최신)
      entityManager.detach(opened);
    }
    // 아직 나가지 않은 첫 요청 문자(모으기로 미뤄진 것). 서비스 안 알림으로 이미 봤으면 보내기 전 취소한다(#471)
    for (UUID requestId : shown.keySet()) {
      notices
          .findByRequest(
              requestId,
              EnumSet.of(NoticeKind.REQUEST),
              NoticeChannel.SMS,
              EnumSet.of(NoticeStatus.REQUESTED))
          .stream()
          .filter(n -> myParty.equals(n.getRecipientPartyId()))
          .forEach(n -> {
            candidates.add(n.getId());
            // 작업자가 바꿀 수 있는 문자 통지라 연 통지처럼 떼어 내고 잠그며 새로 읽는다(그 사이 보냈으면 SENT로 보고 취소하지 않음)
            entityManager.detach(n);
          });
    }
    Instant now = clock.instant();
    int viewed = 0;
    List<Notice> unsent = new ArrayList<>();
    for (Notice notice : notices.lockAllInIdOrder(candidates)) {
      if (!myParty.equals(notice.getRecipientPartyId())
          || !shown.containsKey(notice.getResponseRequestId())) {
        continue;
      }
      boolean changed;
      if (notice.getChannel() == NoticeChannel.IN_APP) {
        changed = RESPONSE_KINDS.contains(notice.getKind()) && notice.markInAppViewed(now);
      } else if (notice.getStatus() == NoticeStatus.REQUESTED) {
        unsent.add(notice);
        changed = false;
      } else if (opened == null) {
        changed = false;
      } else {
        // 같은 문자(묶음)이고 이 열람보다 앞서 보낸 문자만. 열람 뒤에 보낸 것으로 적힌 문자는 증거가 아니다(링크 열람과 같음)
        changed =
            Objects.equals(opened.getBatchLeadId(), notice.getBatchLeadId())
                && notice.getSentAt() != null
                && !notice.getSentAt().isAfter(now)
                && notice.markViewed(now);
      }
      if (changed) {
        waitStart.reached(notice, now);
        viewed++;
      }
    }
    unsentCancel.cancelSeen(unsent, myParty, now);
    return new RequestsShown.Result(viewed);
  }
}
