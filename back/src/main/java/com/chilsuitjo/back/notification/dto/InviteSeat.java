package com.chilsuitjo.back.notification.dto;

import java.util.Objects;
import java.util.UUID;

/**
 * 수신 거부한 번호로 초대된 다른 호실의 자리 하나({@code InvitePhoneOptOuts#otherInviteSeats}, #754). 번호는 담지 않는다. 호실마다
 * 따로 비울 때 {@code clearInvitePhoneForOptOut(roomRecordId, partyId, 수신 거부 HMAC)}에 그대로 넘긴다.
 */
public record InviteSeat(UUID roomRecordId, UUID partyId) {

  public InviteSeat {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(partyId, "partyId");
  }
}
