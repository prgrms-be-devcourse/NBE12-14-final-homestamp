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
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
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
 * <p>모은 문자(NOTI-1)의 이끈 통지 링크를 열면 03 K대로 그 문자의 통지가 모두 열람이지만, 화면이 그 요청들을 함께 보여 줄 때만 맞다. 지금 화면({@code
 * pathOfOpened})은 응답 대상 하나로만 가므로 {@code app.notice.batch-open}(기본 꺼짐)이 켜질 때까지는 연 통지만 열람으로 둔다. 모은 다른
 * 통지의 기다림은 전달 결과(같은 문자라 함께 전달됨)나 그 요청을 직접 연 때부터 시작된다.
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
  private final boolean batchOpen;

  /**
   * @param batchOpen 모은 문자의 이끈 통지 링크를 열면 그 문자의 통지를 모두 열람으로 할지. 화면이 그 요청들을 함께 보여 주게 된 뒤에만 켠다
   */
  public MemberNoticeOpenService(
      NoticeRepository notices,
      ResponseRequestRepository requests,
      RecipientDirectory recipients,
      RoomGateReader rooms,
      NoticeWaitStart waitStart,
      Clock clock,
      @Value("${app.notice.batch-open:false}") boolean batchOpen) {
    this.notices = notices;
    this.requests = requests;
    this.recipients = recipients;
    this.rooms = rooms;
    this.waitStart = waitStart;
    this.clock = clock;
    this.batchOpen = batchOpen;
  }

  @Transactional
  public NoticeOpened open(UUID memberId, UUID noticeId) {
    Notice seen =
        notices
            .findById(noticeId)
            .filter(n -> opens(n, memberId))
            .orElseThrow(MemberNoticeOpenService::notFound);
    rooms.lockAndRead(seen.getRoomRecordId(), Actor.server());
    // 묶음 열람이 켜져 있고(batchOpen) 모은 문자(NOTI-1)를 이끈 통지면 그 문자에 담긴 같은 받는 자리의 통지를 모두 ID 순서로 잠근다(결과 조회와 같은
    // 순서). 혼자 보낸 문자는 자기 하나다
    List<UUID> members =
        batchOpen && noticeId.equals(seen.getBatchLeadId())
            ? notices.findBatchMemberIds(noticeId, seen.getRecipientPartyId()).stream()
                .sorted()
                .toList()
            : List.of(noticeId);
    Map<UUID, Notice> locked = new HashMap<>();
    for (UUID id : members.contains(noticeId) ? members : List.of(noticeId)) {
      notices.findForUpdate(id).ifPresent(n -> locked.put(id, n));
    }
    Notice notice =
        Optional.ofNullable(locked.get(noticeId))
            .filter(n -> opens(n, memberId))
            .orElseThrow(MemberNoticeOpenService::notFound);
    ResponseRequest request =
        requests
            .findById(notice.getResponseRequestId())
            .orElseThrow(() -> new IllegalStateException("통지에 걸린 응답 요청이 없어요"));
    Instant now = clock.instant();
    view(notice, request, now);
    // 묶음 열람이 켜져 있으면 같은 문자에 담긴 다른 통지도 열람이다(03 K "모은 문자의 링크로 확인 카드를 열면 그 문자에 담긴 통지가 모두 열람"). 받는 자리가
    // 같고 보낸
    // 통지만(보내기 전 취소된 줄은 묶음 ID가 다름), 요청마다 열려 있을 때만 기다림을 시작한다. 답은 요청마다 따로다
    for (Notice member : locked.values()) {
      if (member == notice
          || !notice.getId().equals(member.getBatchLeadId())
          || !member.getRecipientPartyId().equals(notice.getRecipientPartyId())) {
        continue;
      }
      requests.findById(member.getResponseRequestId()).ifPresent(r -> view(member, r, now));
    }
    return new NoticeOpened(notice.getRoomRecordId(), request.target());
  }

  private void view(Notice notice, ResponseRequest request, Instant now) {
    // 열람 뒤에 보낸 것으로 적힌 문자는 이 열람의 증거가 아니다(서버 시계가 뒤로 감). 링크 열람과 같다
    boolean sentBefore = notice.getSentAt() != null && !notice.getSentAt().isAfter(now);
    if (request.isOpen() && sentBefore && notice.markViewed(now)) {
      waitStart.reached(notice, now);
    }
  }

  /** 회원 문자이고, 받는 자리의 지금 회원이 이 회원인가. */
  private boolean opens(Notice notice, UUID memberId) {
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
