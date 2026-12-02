package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.service.ActionRequestContext;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.CorrectionAwaitingConfirm;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.InspectionAwaitingReshare;
import com.chilsuitjo.back.notification.dto.MoneyAwaiting;
import com.chilsuitjo.back.notification.dto.OpenRequestCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RepairAwaitingReshare;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RequestKind;
import java.time.Instant;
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
  private final RepairsAwaitingReshare repairs;
  private final CorrectionsAwaitingConfirm corrections;
  private final InspectionsAwaitingReshare inspections;
  private final ResponseRequestRepository requests;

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

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public int onResharing(UUID roomRecordId, UUID resumedPartyId) {
    Objects.requireNonNull(roomRecordId, "roomRecordId");
    Objects.requireNonNull(resumedPartyId, "resumedPartyId");
    RoomParties parties = counterparts.read(roomRecordId, PartySide.LANDLORD);
    PartyFacts resumed;
    if (resumedPartyId.equals(parties.mine().partyId())) {
      resumed = parties.mine();
    } else if (resumedPartyId.equals(parties.counterpart().partyId())) {
      resumed = parties.counterpart();
    } else {
      throw new IllegalArgumentException("그 호실의 자리가 아님");
    }
    if (resumed.presence() != PartyPresence.CONNECTED || resumed.sharingStoppedAt() != null) {
      // 자리를 바꾸고 flush한 뒤에 부르는 계약이다. 어기면 공유 중단 제한 때문에 아무것도 열지 못하고 지나가므로 되돌린다
      throw new IllegalStateException("다시 공유한 자리가 아님");
    }
    int opened = 0;
    for (RepairAwaitingReshare repair : repairs.ofResharing(roomRecordId)) {
      RequestTarget target = RequestTarget.of(TargetKind.REPAIR_CASE, repair.repairCaseId());
      if (openIfUnasked(
          parties, roomRecordId, repair.kind(), target, repair.baseSide(), repair.factAt())) {
        opened++;
      }
    }
    for (CorrectionAwaitingConfirm correction : corrections.of(roomRecordId)) {
      if (openIfUnasked(
          parties,
          roomRecordId,
          RequestKind.CORRECTION_CONFIRM,
          correction.target(),
          correction.baseSide(),
          correction.lastWaitingAt())) {
        opened++;
      }
    }
    for (InspectionAwaitingReshare inspection : inspections.ofResharing(roomRecordId)) {
      if (openInspectionIfUnasked(parties, roomRecordId, inspection)) {
        opened++;
      }
    }
    opened += openPaymentRequestsOnResharing(roomRecordId, parties);
    return opened;
  }

  /**
   * 점검은 방향(점검 × 요청한 측)마다 하나인 점검 확인 요청을, 그 방향에 요청이 한 번도 없었거나 마지막 요청이 사실 시각({@code factAt}) 전에 닫혔을 때만
   * 연다(03 1-4 "그 판에 요청이 없었으면 만든다", #737). 상대가 공유를 그만둔 동안 남은 사람이 더하거나 보충한 항목, 그동안 보낸 [확인 요청]이 여기 든다.
   * 마지막 요청이 열려 있거나 그 뒤에 닫혔으면(공유 중단으로 닫힌 것 포함) 되살리지 않고 요청한 쪽의 [확인 요청] 다시로 남긴다(03 6-6 8번, #314 Q6).
   * 새로 열면 같은 방향의 옛 확인 기다림 항목도 새 요청의 기한을 따르고, 닫힌 옛 요청의 통지·전달·열람 근거는 쓰지 않는다(decisions 2026-12-01
   * #737).
   */
  private boolean openInspectionIfUnasked(
      RoomParties parties, UUID roomRecordId, InspectionAwaitingReshare inspection) {
    RequestKind kind = RequestKind.INSPECTION_CONFIRM;
    if (!parties.canOpen(kind)) {
      return false;
    }
    boolean asked =
        requests
            .findLatestInspectionConfirm(inspection.inspectionId(), inspection.baseSide())
            .map(r -> r.getClosedAt() == null || !r.getClosedAt().isBefore(inspection.factAt()))
            .orElse(false);
    if (asked || !waits.canAsk(roomRecordId, kind, inspection.baseSide())) {
      return false;
    }
    RequestTarget target = RequestTarget.of(TargetKind.INSPECTION, inspection.inspectionId());
    return waits
        .open(new OpenRequestCommand(roomRecordId, kind, target, inspection.baseSide()))
        .created();
  }

  /**
   * 다시 공유 때 지불의 금액 확인 요청을 받는 측 둘 다로 연다(#471 A 7297501920 1번). 지불은 그 판에 요청이 한 번도 없었던 것만 포트가 주므로 시각을
   * 넘기지 않는다. 제안({@code PROPOSAL})은 판정 기준을 C 답(#471 D 7298952277 마지막 줄)으로 정한 뒤 연다. 그래서 지금은 포트가 준 것
   * 가운데 금액 확인만 쓴다.
   *
   * <p>공개 시각({@code markShown})은 그 측의 보이는 범위가 실제로 열렸을 때만 채운다: 그 측과 상대 모두 공유 중단 제한이 없을 때다(#692 포트
   * 계약, A 7297501920 3번). 둘 다 그만뒀다가 한쪽만 다시 공유했으면 채우지 않고 나머지가 다시 공유할 때 채운다.
   */
  private int openPaymentRequestsOnResharing(UUID roomRecordId, RoomParties parties) {
    int opened = 0;
    Instant at = requestContext.at();
    for (PartySide recipient : PartySide.values()) {
      for (MoneyAwaitingConfirm port : money) {
        for (MoneyAwaiting item : port.of(roomRecordId, recipient, null)) {
          if (item.kind() != RequestKind.AMOUNT_CONFIRM
              || item.requestedBySide() == recipient
              || !parties.canOpen(item.kind())
              || !waits.canAsk(roomRecordId, item.kind(), item.requestedBySide())) {
            continue;
          }
          if (waits
              .open(
                  new OpenRequestCommand(
                      roomRecordId, item.kind(), item.target(), item.requestedBySide()))
              .created()) {
            opened++;
          }
        }
      }
      RoomParties seen = counterparts.read(roomRecordId, recipient);
      if (seen.mySharingStoppedApplies() || seen.counterpartSharingStoppedApplies()) {
        continue;
      }
      for (MoneyAwaitingConfirm port : money) {
        port.markShown(roomRecordId, recipient, at);
      }
    }
    return opened;
  }

  /**
   * 그 판에 묻지 않은 것만 연다(03 1-4 "그 판에 요청이 없었으면 만든다", #314 A 답 3번): 그 건·종류의 요청이 한 번도 없었거나, 마지막 요청이 사실이
   * 생긴 시각({@code factAt}) 전에 닫혔을 때. 마지막 요청이 열려 있거나 그 뒤에 닫혔으면(공유 중단으로 닫힌 것 포함) 열지 않는다. 초대 거절({@code
   * INVITE_REJECTED})로 닫힌 요청도 시각으로만 가른다(포트 계약. 거절 뒤에는 다시 초대·연결이 그 요청을 연다, {@link
   * InviteRequestLinker}). {@code canOpen}은 {@code canAsk}에도 들어 있지만 포트 계약대로 부르는 쪽이 먼저 본다.
   */
  private boolean openIfUnasked(
      RoomParties parties,
      UUID roomRecordId,
      RequestKind kind,
      RequestTarget target,
      PartySide baseSide,
      Instant factAt) {
    if (!parties.canOpen(kind)) {
      return false;
    }
    boolean asked =
        requests
            .findLatest(kind, target)
            .map(r -> r.getClosedAt() == null || !r.getClosedAt().isBefore(factAt))
            .orElse(false);
    if (asked || !waits.canAsk(roomRecordId, kind, baseSide)) {
      return false;
    }
    return waits.open(new OpenRequestCommand(roomRecordId, kind, target, baseSide)).created();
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
