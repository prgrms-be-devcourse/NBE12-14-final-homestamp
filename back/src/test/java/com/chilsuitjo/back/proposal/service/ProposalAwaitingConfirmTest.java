package com.chilsuitjo.back.proposal.service;

import static com.chilsuitjo.back.global.common.PartySide.TENANT;
import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.proposal.entity.Proposal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ProposalAwaitingConfirmTest {

  @ParameterizedTest
  @CsvSource({
    "TENANT, ANSWERED, 0, true",
    "TENANT, ANSWERED, 1, true",
    "TENANT, WITHDRAWN, 0, true",
    "TENANT, ANSWERED, -1, false",
    "LANDLORD, ANSWERED, 0, false"
  })
  void 답함이나_거둠은_현재_안을_낸_측이_그_안을_만들고_연_요청일_때만_이미_물었다(
      PartySide requester, RequestStatus status, long secondsAfterProposal, boolean asked) {
    UUID repair = UUID.randomUUID();
    Instant proposedAt = Instant.parse("2026-12-01T00:00:00Z");
    Proposal waiting =
        Proposal.forRepairCase(UUID.randomUUID(), repair, TENANT, null, null, 1, false, proposedAt);
    RequestView latest =
        new RequestView(
            UUID.randomUUID(),
            RequestKind.PROPOSAL,
            RequestTarget.of(TargetKind.REPAIR_CASE, repair),
            requester,
            status,
            proposedAt.plusSeconds(secondsAfterProposal),
            null,
            null,
            null,
            null,
            null);

    assertThat(ProposalAwaitingConfirm.asked(Optional.of(latest), waiting)).isEqualTo(asked);
  }
}
