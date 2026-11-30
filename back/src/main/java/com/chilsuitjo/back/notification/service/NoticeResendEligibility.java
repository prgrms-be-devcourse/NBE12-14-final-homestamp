package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.NoticeResendState.Block;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import org.springframework.stereotype.Component;

/**
 * 이 통지를 지금 다시 보낼 수 있는지(06 NOTI-6b, 03 1-1 "최종 실패"). 잠그지 않고 읽기만 한다. 보낸 쪽 목록의 {@code resend} 칸(06 4-9
 * {@code GET /api/rooms/{id}/sent-requests})과 다시 보내기 실행({@code NoticeResendStateStore})이 같은 판단을 쓴다.
 * 목록은 버튼을 띄울지만 정하고, 실행은 호실·통지를 잠근 뒤 이 판단을 다시 해 최종으로 거른다(목록과 실행 사이에 바뀐 것은 실행이 막는다).
 *
 * <ul>
 *   <li>{@link Block#USED}: 다시 보낸 통지이거나 이미 다시 보냈다(통지마다 한 번)
 *   <li>{@link Block#NOT_NOW}: 최종 실패한 응답 요청 문자가 아니거나, 요청이 기다리는 중이 아니거나, 뒤에 만든 문자가 있거나, 받는 회원이 서비스 안
 *       알림을 열었거나, 지금 받을 수 없다(호실 단계·받는 자리·문자 켬·공유 중단·초대 링크 무효·수신 거부)
 *   <li>{@link Block#NONE}: 다시 보낼 수 있다
 * </ul>
 */
@Component
public class NoticeResendEligibility {

  private final NoticeRepository notices;
  private final ResponseRequestRepository requests;
  private final CounterpartReader counterparts;
  private final RecipientDirectory recipients;
  private final InviteLinks inviteLinks;
  private final SmsOptOuts optOuts;

  public NoticeResendEligibility(
      NoticeRepository notices,
      ResponseRequestRepository requests,
      CounterpartReader counterparts,
      RecipientDirectory recipients,
      InviteLinks inviteLinks,
      SmsOptOuts optOuts) {
    this.notices = notices;
    this.requests = requests;
    this.counterparts = counterparts;
    this.recipients = recipients;
    this.inviteLinks = inviteLinks;
    this.optOuts = optOuts;
  }

  public Block check(Notice notice) {
    if (notice.isResend() || notices.findByResendOfNoticeId(notice.getId()).isPresent()) {
      return Block.USED;
    }
    if (!notice.isResendable()) {
      return Block.NOT_NOW;
    }
    ResponseRequest request = requests.findById(notice.getResponseRequestId()).orElseThrow();
    if (request.getStatus() != RequestStatus.WAITING
        || notices.existsLaterSms(request.getId(), notice.getCreatedAt(), notice.getId())
        || notices.existsViewedInApp(request.getId(), notice.getRecipientPartyId())
        || !canReceive(notice, request)) {
      return Block.NOT_NOW;
    }
    return Block.NONE;
  }

  private boolean canReceive(Notice notice, ResponseRequest request) {
    RoomParties parties = counterparts.read(notice.getRoomRecordId(), request.getRequestedBySide());
    if (!parties.canOpen(request.getKind())) {
      return false; // 지금 호실 단계에서 이 종류는 문자를 내지 않는다(재통지와 같음, RenotifyStateStore)
    }
    PartyFacts counterpart = parties.counterpart();
    if (counterpart == null || !notice.getRecipientPartyId().equals(counterpart.partyId())) {
      return false;
    }
    Recipient recipient = recipients.resolve(notice.getRecipientPartyId());
    String phone;
    if (counterpart.presence() == PartyPresence.CONNECTED
        && recipient instanceof Recipient.VerifiedMember(var memberId, var memberPhone)) {
      if (!counterpart.smsEnabled()
          || (parties.counterpartSharingStoppedApplies()
              && request.getKind() != RequestKind.END_REQUEST)) {
        return false;
      }
      phone = memberPhone;
    } else if (counterpart.presence() == PartyPresence.INVITED
        && recipient instanceof Recipient.Invitee(var inviteePhone)) {
      if (notice.getLinkId() != null && inviteLinks.isInvalidatedInvite(notice.getLinkId())) {
        return false;
      }
      phone = inviteePhone;
    } else {
      return false;
    }
    return !optOuts.isOptedOut(phone);
  }
}
