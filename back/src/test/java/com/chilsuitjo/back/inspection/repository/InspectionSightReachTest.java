package com.chilsuitjo.back.inspection.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.rule.RequestReach;
import com.chilsuitjo.back.notification.rule.RoomPhase;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 점검 확인 요청을 여는 판단({@link InspectionSight#reachable})이 D 공통 함수 "지금 물을 수 있나"({@code
 * RequestReach.canAskNow}, #314 선행 계약 1, #590)와 같은지 본다. 점검 확인은 거주 중·거주 종료 뒤 모두 열 수 있어(03 K) 호실 단계는
 * 두 단계에서 본다. 정산 완료 뒤는 점검 행동 자체를 pipeline이 막는다.
 */
class InspectionSightReachTest {

  private static final Instant STOPPED = Instant.parse("2026-11-20T00:00:00Z");

  @Test
  void 점검_확인을_여는_판단은_공통_함수와_같다() {
    List<Instant> stops = Arrays.asList(null, STOPPED);
    for (RoomPhase phase : List.of(RoomPhase.LIVING, RoomPhase.ENDED)) {
      for (PartyPresence presence : PartyPresence.values()) {
        for (Instant mine : stops) {
          for (Instant counterpart : stops) {
            RoomParties room =
                new RoomParties(
                    phase, facts(PartyPresence.CONNECTED, mine), facts(presence, counterpart));
            assertThat(InspectionSight.reachable(room))
                .as("%s %s 내 중단 %s 상대 중단 %s", phase, presence, mine, counterpart)
                .isEqualTo(RequestReach.canAskNow(room, RequestKind.INSPECTION_CONFIRM));
          }
        }
      }
    }
  }

  private static PartyFacts facts(PartyPresence presence, Instant sharingStoppedAt) {
    boolean member = presence == PartyPresence.CONNECTED;
    return new PartyFacts(
        presence == PartyPresence.EMPTY ? null : UUID.randomUUID(),
        member ? UUID.randomUUID() : null,
        presence,
        // 공유 중단 시각은 회원 자리와 탈퇴한 자리에만 남는다
        member || presence == PartyPresence.WITHDRAWN ? sharingStoppedAt : null,
        false,
        false,
        null);
  }
}
