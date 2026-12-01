package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.Recipient;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.NoticeFailureCause;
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
 *   <li>{@link Block#USED}: 이미 다시 보냈거나 다시 보낼 횟수를 다 썼다. 다시 보내기는 처음 통지와 그 다시 보내기들(묶음) 전체에서 두 번까지이고, 두
 *       번째는 첫 다시 보내기가 운영 원인({@link NoticeFailureCause#OPERATIONAL})으로 실패했을 때만 연다(#588 A·D 합의
 *       7277913180). 그 밖의 이유(받는 사람 거부·결과 모름·기한 지남·확인되지 않은 운영 원인)로 실패한 다시 보내기와 두 번째 다시 보내기는 더 열지 않는다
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
    if (notices.findByResendOfNoticeId(notice.getId()).isPresent() || !withinResendCount(notice)) {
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

  /**
   * 이 통지를 다시 보내도 묶음 전체 두 번을 넘지 않나. 처음 통지는 늘 된다. 첫 다시 보내기(부모가 처음 통지)는 운영 원인으로 실패했을 때만 되고, 두 번째 다시
   * 보내기(부모도 다시 보낸 통지)는 안 된다. 같은 통지를 두 번 다시 보내지 않는 것은 V25 유니크가 지킨다.
   */
  private boolean withinResendCount(Notice notice) {
    if (!notice.isResend()) {
      return true;
    }
    if (notice.getFailureCause() != NoticeFailureCause.OPERATIONAL) {
      return false;
    }
    return notices
        .findById(notice.getResendOfNoticeId())
        .map(parent -> !parent.isResend())
        .orElse(false);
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
