package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.NoticeOpened;
import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.NoticeChannel;
import com.chilsuitjo.back.notification.rule.NoticeStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 문자 링크 열기(06 NOTI-3c, 4-1 {@code POST /api/me/notices/{id}/open}, #533). 회원 문자에는 토큰 없이 {@code
 * /r/{noticeId}}가 붙고, 로그인한 본인만 열 수 있다. 그래서 문자가 다른 사람에게 가도 내용이 드러나지 않는다(LINK-2와 같은 목적).
 *
 * <ul>
 *   <li>그 통지가 회원 문자(문자 채널, 초대 링크 없음, 응답 요청에 걸림, 보내기 전 취소가 아님)이고, 로그인한 회원이 그 통지의 받는 자리의 <b>지금</b>
 *       회원일 때만 연다. 아니면 있는지 없는지 가리지 않고 {@code NOT_FOUND}다(탈퇴·자리 떠남 포함)
 *   <li>요청이 열려 있고(기다림·미확인) 통지가 이미 보낸 문자({@code SENT}·{@code DELIVERED})면 처음 열 때 열람으로 바꾸고({@link
 *       Notice#markViewed}) {@link NoticeWaitStart#reached}로 기다림을 시작한다. 다시 열면 바뀌지 않고 같은 답이다
 *   <li>요청이 답함·닫힘이면 열람 시각을 적지 않고 200으로 상세를 알려 준다(기다림이 이미 끝남). 열람은 응답이 아니다(03 K)
 *   <li>최종 실패한 통지({@code FAILED}, 결과를 모른 채 실패 포함)는 열람으로 바꾸지 않는다. 늦은 열람을 증거로 받을지는 문자를 켜기 전에 정한다(#539
 *       A 리뷰 1번). 링크 열람({@link NoticeWaitStart#linkViewed})과 같은 규칙이다
 *   <li>여는 것으로 문자 설정({@code smsEnabled})을 바꾸지 않는다(NOTI-8b: 끄기는 화면의 [끄기] → {@code POST /api/me})
 * </ul>
 *
 * <p>모은 문자(NOTI-1)의 이끈 통지 링크를 열면 연 통지만 열람이고, 그 문자에 담긴 열린 요청을 {@code batch}로 돌려준다(A #678
 * 7298780547). 나머지 통지는 화면이 목록(또는 남은 한 건)을 실제로 그린 뒤 {@link RequestsShownService}가 열람으로 적는다(03 K "모은
 * 문자의 링크를 열어 그 문자에 담긴 요청 목록을 보여 주면 그 문자의 통지가 모두 열람"). 열기만 하고 그리지 못한 요청은 열람이 아니다.
 *
 * <p>잠금은 서비스 안 알림 읽음과 같다(호실 → 통지 → 요청, 09 3장 "잠금"). 남의 통지에 호실을 잠그지 않게 잠그기 전에 받는 사람을 먼저 보고, 잠근 뒤 다시
 * 본다.
 */
@Service
public class MemberNoticeOpenService {

  private final NoticeRepository notices;
  private final ResponseRequestRepository requests;
  private final RecipientDirectory recipients;
  private final RoomGateReader rooms;
  private final NoticeWaitStart waitStart;
  private final Clock clock;

  public MemberNoticeOpenService(
      NoticeRepository notices,
      ResponseRequestRepository requests,
      RecipientDirectory recipients,
      RoomGateReader rooms,
      NoticeWaitStart waitStart,
      Clock clock) {
    this.notices = notices;
    this.requests = requests;
    this.recipients = recipients;
    this.rooms = rooms;
    this.waitStart = waitStart;
    this.clock = clock;
  }

  @PersistenceContext private EntityManager entityManager;

  @Transactional
  public NoticeOpened open(UUID memberId, UUID noticeId) {
    Notice seen =
        notices
            .findById(noticeId)
            .filter(n -> opens(n, memberId))
            .orElseThrow(MemberNoticeOpenService::notFound);
    rooms.lockAndRead(seen.getRoomRecordId(), Actor.server());
    // 앞에서 읽어 둔 통지를 떼어 내고 잠그며 새로 읽는다. 읽어 둔 채 잠그면 잠금이 그 값을 다시 읽지 않고 version만 맞춰 보다가, 같은 링크를 동시에
    // 연 앞 열람이 커밋했으면 409가 된다(#678 브라우저 확인)
    entityManager.detach(seen);
    Notice notice =
        notices
            .findForUpdate(noticeId)
            .filter(n -> opens(n, memberId))
            .orElseThrow(MemberNoticeOpenService::notFound);
    ResponseRequest request =
        requests
            .findById(notice.getResponseRequestId())
            .orElseThrow(() -> new IllegalStateException("통지에 걸린 응답 요청이 없어요"));
    view(notice, request, clock.instant());
    return new NoticeOpened(notice.getRoomRecordId(), request.target(), batch(notice));
  }

  /**
   * 모은 문자를 이끈 통지면 그 문자에 담긴 같은 받는 자리의 통지가 걸린 요청 가운데 아직 열린 것(통지 순서, 같은 요청은 한 번). 문자에 통지가 하나뿐이면
   * null(혼자 나간 문자).
   */
  private List<NoticeOpened.BatchItem> batch(Notice lead) {
    if (!lead.getId().equals(lead.getBatchLeadId())) {
      return null;
    }
    List<UUID> members =
        notices.findBatchMemberIds(lead.getId(), lead.getRecipientPartyId()).stream()
            .sorted()
            .toList();
    if (members.size() < 2) {
      return null;
    }
    Map<UUID, NoticeOpened.BatchItem> open = new LinkedHashMap<>();
    for (UUID id : members) {
      notices
          .findById(id)
          .map(Notice::getResponseRequestId)
          .filter(requestId -> !open.containsKey(requestId))
          .flatMap(requests::findById)
          .filter(ResponseRequest::isOpen)
          .ifPresent(r ->
              open.put(r.getId(), new NoticeOpened.BatchItem(r.getId(), r.getKind(), r.target())));
    }
    return List.copyOf(open.values());
  }

  private void view(Notice notice, ResponseRequest request, Instant now) {
    // 열람 뒤에 보낸 것으로 적힌 문자는 이 열람의 증거가 아니다(서버 시계가 뒤로 감). 링크 열람과 같다
    boolean sentBefore = notice.getSentAt() != null && !notice.getSentAt().isAfter(now);
    if (request.isOpen() && sentBefore && notice.markViewed(now)) {
      waitStart.reached(notice, now);
    }
  }

  /** 회원 문자이고, 받는 자리의 지금 회원이 이 회원인가({@link RequestsShownService}의 연 통지 검사도 같은 기준). */
  boolean opens(Notice notice, UUID memberId) {
    if (notice.getChannel() != NoticeChannel.SMS
        || notice.getLinkId() != null
        || notice.getResponseRequestId() == null
        || notice.getStatus() == NoticeStatus.CANCELLED) {
      return false;
    }
    UUID current =
        switch (recipients.resolve(notice.getRecipientPartyId())) {
          case Recipient.VerifiedMember m -> m.memberId();
          case Recipient.UnverifiedMember m -> m.memberId();
          default -> null;
        };
    return memberId.equals(current);
  }

  private static BusinessException notFound() {
    return new BusinessException(ErrorCode.NOT_FOUND);
  }
}
