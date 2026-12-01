package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** {@link CounterpartWithdrawalNotices}의 운영 구현. 남은 자리는 {@link CounterpartReader}로 읽는다. */
@Service
@RequiredArgsConstructor
public class JpaCounterpartWithdrawalNotices implements CounterpartWithdrawalNotices {

  private final CounterpartReader counterparts;
  private final InAppNotifier inApp;
  private final ActiveRecipients recipients;

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean counterpartWithdrew(
      UUID roomRecordId, PartySide withdrawerSide, boolean revealed) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(withdrawerSide, "withdrawerSide");
    PartyFacts remaining = counterparts.read(roomRecordId, withdrawerSide).counterpart();
    if (remaining.presence() != PartyPresence.CONNECTED || remaining.memberId() == null) {
      return false;
    }
    if (!recipients.holdActive(remaining.memberId())) {
      return false;
    }
    inApp.notify(
        InfoCommand.room(
            remaining.memberId(),
            roomRecordId,
            revealed
                ? InAppTopic.COUNTERPART_WITHDRAWN_REVEALED
                : InAppTopic.COUNTERPART_WITHDRAWN));
    return true;
  }
}
