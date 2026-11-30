package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RequestReachTest {

  private static final Instant STOPPED = Instant.parse("2026-11-30T00:00:00Z");

  @Test
  void 링크로_볼_수_있는_종류는_초대된_상대에게도_묻고_돈_종류는_연결된_상대에게만_묻는다() {
    RoomParties invited = parties(RoomPhase.LIVING, PartyPresence.INVITED, null);
    for (RequestKind kind :
        new RequestKind[] {
          RequestKind.DEFECT_CONFIRM, RequestKind.CLOSE_CONFIRM, RequestKind.INSPECTION_CONFIRM
        }) {
      assertThat(RequestReach.canAskNow(invited, kind)).as(kind.name()).isTrue();
    }
    for (RequestKind kind :
        new RequestKind[] {
          RequestKind.AMOUNT_CONFIRM,
          RequestKind.PROPOSAL,
          RequestKind.RECEIPT_CONFIRM,
          RequestKind.CORRECTION_CONFIRM,
          RequestKind.SETTLE_FINISH
        }) {
      assertThat(RequestReach.canAskNow(invited, kind)).as(kind.name()).isFalse();
    }
    for (RequestKind kind : RequestKind.values()) {
      assertThat(
              RequestReach.canAskNow(
                  parties(RoomPhase.LIVING, PartyPresence.CONNECTED, null), kind))
          .as(kind.name())
          .isTrue();
    }
  }

  @Test
  void 탈퇴_거절_상대_없음에게는_어떤_종류도_묻지_않는다() {
    for (PartyPresence presence :
        new PartyPresence[] {
          PartyPresence.WITHDRAWN,
          PartyPresence.REJECTED,
          PartyPresence.EMPTY,
          PartyPresence.NUMBER_ONLY
        }) {
      for (RequestKind kind : RequestKind.values()) {
        assertThat(RequestReach.canAskNow(parties(RoomPhase.LIVING, presence, null), kind))
            .as(presence + " " + kind)
            .isFalse();
      }
    }
  }

  @Test
  void 공유_중단이면_거주_종료_요청만_묻는다() {
    RoomParties stopped = parties(RoomPhase.LIVING, PartyPresence.CONNECTED, STOPPED);
    assertThat(RequestReach.canAskNow(stopped, RequestKind.END_REQUEST)).isTrue();
    assertThat(RequestReach.canAskNow(stopped, RequestKind.DEFECT_CONFIRM)).isFalse();
    RoomParties iStopped =
        new RoomParties(
            RoomPhase.LIVING,
            facts(PartyPresence.CONNECTED, STOPPED),
            facts(PartyPresence.CONNECTED, null));
    assertThat(RequestReach.canAskNow(iStopped, RequestKind.END_REQUEST)).isTrue();
    assertThat(RequestReach.canAskNow(iStopped, RequestKind.PROPOSAL)).isFalse();
  }

  @Test
  void 공유_중단으로_막는_것은_거주_종료_요청을_뺀_종류이고_재통지_미확인도_같은_규칙이다() {
    RoomParties counterpartStopped = parties(RoomPhase.LIVING, PartyPresence.CONNECTED, STOPPED);
    RoomParties iStopped =
        new RoomParties(
            RoomPhase.LIVING,
            facts(PartyPresence.CONNECTED, STOPPED),
            facts(PartyPresence.CONNECTED, null));
    for (RoomParties stopped : List.of(counterpartStopped, iStopped)) {
      assertThat(RequestReach.blockedBySharingStop(stopped, RequestKind.END_REQUEST)).isFalse();
      for (RequestKind kind : RequestKind.values()) {
        if (kind != RequestKind.END_REQUEST) {
          assertThat(RequestReach.blockedBySharingStop(stopped, kind)).as(kind.name()).isTrue();
        }
      }
    }
    RoomParties none = parties(RoomPhase.LIVING, PartyPresence.CONNECTED, null);
    assertThat(RequestReach.blockedBySharingStop(none, RequestKind.DEFECT_CONFIRM)).isFalse();
  }

  @Test
  void 호실_단계에서_열_수_없는_종류는_묻지_않는다() {
    RoomParties ended = parties(RoomPhase.ENDED, PartyPresence.CONNECTED, null);
    assertThat(RequestReach.canAskNow(ended, RequestKind.CLOSE_CONFIRM)).isFalse();
    assertThat(RequestReach.canAskNow(ended, RequestKind.SETTLE_FINISH)).isTrue();
    RoomParties settled = parties(RoomPhase.SETTLED, PartyPresence.CONNECTED, null);
    assertThat(RequestReach.canAskNow(settled, RequestKind.SETTLE_FINISH)).isFalse();
  }

  @Test
  void 받을_사람이_돌아오지_않는_것은_탈퇴뿐이다() {
    assertThat(RequestReach.receiverGone(parties(RoomPhase.LIVING, PartyPresence.WITHDRAWN, null)))
        .isTrue();
    for (PartyPresence presence :
        new PartyPresence[] {
          PartyPresence.EMPTY,
          PartyPresence.NUMBER_ONLY,
          PartyPresence.INVITED,
          PartyPresence.CONNECTED,
          PartyPresence.REJECTED
        }) {
      assertThat(RequestReach.receiverGone(parties(RoomPhase.LIVING, presence, null)))
          .as(presence.name())
          .isFalse();
    }
  }

  private static RoomParties parties(
      RoomPhase phase, PartyPresence counterpart, Instant counterpartStopped) {
    return new RoomParties(
        phase, facts(PartyPresence.CONNECTED, null), facts(counterpart, counterpartStopped));
  }

  private static PartyFacts facts(PartyPresence presence, Instant sharingStoppedAt) {
    boolean member = presence == PartyPresence.CONNECTED;
    return new PartyFacts(
        presence == PartyPresence.EMPTY ? null : UUID.randomUUID(),
        member ? UUID.randomUUID() : null,
        presence,
        sharingStoppedAt,
        true,
        false,
        null);
  }
}
