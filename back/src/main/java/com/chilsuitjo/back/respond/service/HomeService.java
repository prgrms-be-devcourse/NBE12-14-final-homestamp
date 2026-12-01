package com.chilsuitjo.back.respond.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.payment.service.PaymentReader;
import com.chilsuitjo.back.repair.service.RepairListService;
import com.chilsuitjo.back.respond.dto.HomeAnswer;
import com.chilsuitjo.back.respond.dto.HomeMoney;
import com.chilsuitjo.back.respond.dto.HomeStale;
import com.chilsuitjo.back.respond.dto.HomeView;
import com.chilsuitjo.back.room.dto.MemberRoom;
import com.chilsuitjo.back.room.rule.RoomStatus;
import com.chilsuitjo.back.room.service.RoomQueryService;
import com.chilsuitjo.back.room.service.RoomViewService;
import com.chilsuitjo.back.settlement.service.MoneyLeftQuery;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 홈 조립(06 4-2 {@code GET /api/me/home}, #369 1단계). 각 도메인의 공개 창구만 부르고 아무것도 바꾸지 않는다.
 *
 * <ul>
 *   <li>호실 범위: 내가 당사자인 호실 전부({@code RoomQueryService.roomsOf}, #370 A-8). 정산 완료와 합류 전 기록은 뺀다(읽기만 되고
 *       그 요청은 정산 완료·합류로 닫힘). {@code rooms} 첫 쪽이 아니라 전부라서 21번째 호실의 요청도 빠지지 않는다
 *   <li>{@code toAnswer}: 호실마다 {@code WaitQuery.awaiting(호실, 내 측)}. 공유 중단 제한이 살아 있으면(누가 그만뒀든) 거주 종료
 *       요청만 담는다(03 B "예외 둘"). 다른 요청은 공유 중단 때 닫혀야 하고, 이 거르기는 그 뒤에도 남기는 방어선이다. 거주 종료 요청은 공유 중단 뒤에도
 *       열리고 답하는 예외라 보이는 범위 기준 시각으로 거르지 않는다
 *   <li>{@code stale}: 거주 중인 호실만 repair 창구({@code RepairListService.stale}, #370 B-2)로 읽는다. 기준·보이는
 *       범위는 repair가 정한다
 *   <li>{@code moneyLeft}: 호실마다 C 창구({@code MoneyLeftQuery.read}, MONEY-5, #369 2단계). 판단·보이는 범위(공유를
 *       그만둔 뒤에는 그 시각까지의 행동)는 C·repair가 정한다. 거주 종료 뒤에도 정산 전까지는 담는다. 후보 상태(처리 완료·종료 확인 대기) 수리 건이 없는
 *       호실은 repair의 한 번 조회({@code roomsWithMoneyCandidates})로 걸러 읽지 않는다(#679). 공유를 그만둔 호실은 보이는 상태가
 *       상태 행과 다를 수 있어 거르지 않고 읽는다
 *   <li>한 칸이라도 읽다 실패하면 응답 전체가 오류다. 그 칸만 빈 값으로 바꾸지 않는다
 *   <li>읽기 전용 REPEATABLE READ 트랜잭션 하나: 호실 목록을 읽은 뒤 같은 요청 안에서 탈퇴·합류가 커밋돼도 칸들이 같은 시점을 본다(그 변경은 다음
 *       조회부터 반영)
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class HomeService {

  private static final Comparator<HomeAnswer> ANSWER_ORDER =
      Comparator.comparing(HomeAnswer::openedAt)
          .thenComparing(a -> a.kind().name())
          .thenComparing(a -> a.target().id());

  private static final Comparator<HomeStale> STALE_ORDER =
      Comparator.comparing(HomeStale::lastActionAt).thenComparing(HomeStale::repairCaseId);

  private final RoomQueryService roomQuery;
  private final RoomViewService roomViews;
  private final WaitQuery waits;
  private final RepairListService repairs;
  private final PaymentReader payments;
  private final MoneyLeftQuery moneyLeft;

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public HomeView home(UUID memberId) {
    List<HomeAnswer> toAnswer = new ArrayList<>();
    List<HomeStale> stale = new ArrayList<>();
    List<HomeMoney> money = new ArrayList<>();
    List<MemberRoom> rooms =
        roomQuery.roomsOf(memberId).stream()
            .filter(room -> room.status() != RoomStatus.SETTLED && !room.joinedAway())
            .toList();
    // 호실 수와 상관없이 요청·오래 멈춘 건 후보를 한 번씩 읽는다(#679). 호실마다의 내용·거르기는 전과 같다
    Map<UUID, PartySide> sides = new LinkedHashMap<>();
    rooms.forEach(room -> sides.put(room.roomRecordId(), room.mySide()));
    Map<UUID, List<RequestView>> awaiting = waits.awaitingIn(sides);
    Set<UUID> staleCandidates =
        repairs.roomsWithStaleCandidates(
            rooms.stream()
                .filter(room -> room.status() == RoomStatus.LIVING && !room.sharingStopped())
                .map(MemberRoom::roomRecordId)
                .toList());
    Set<UUID> moneyCandidates =
        repairs.roomsWithMoneyCandidates(rooms.stream().map(MemberRoom::roomRecordId).toList());
    for (MemberRoom room : rooms) {
      for (RequestView request : awaiting.getOrDefault(room.roomRecordId(), List.of())) {
        if (room.sharingStopped() && request.kind() != RequestKind.END_REQUEST) {
          continue;
        }
        toAnswer.add(HomeAnswer.of(room.roomRecordId(), request, parent(room, memberId, request)));
      }
      // 공유 중단 제한이 살아 있으면 repair도 빈 목록이다(#370 B-2). 읽지 않고 건너뛴다
      // 후보 상태인 수리 건이 없는 호실은 repair도 빈 목록이라 읽지 않는다
      if (room.status() == RoomStatus.LIVING
          && !room.sharingStopped()
          && staleCandidates.contains(room.roomRecordId())) {
        repairs.stale(room.roomRecordId(), memberId).stream()
            .map(line -> HomeStale.of(room.roomRecordId(), line))
            .forEach(stale::add);
      }
      // 돈은 처리 완료·종료 확인 대기 수리 건이 있는 호실만 읽는다(#679). 공유를 그만둔 사람(asOf)은 그 시각에 보이던 상태로 보는데,
      // 남은 상대는 계속 행동해 지금 상태 행이 바뀔 수 있어(종료 확인 대기 → 아직이에요) 상태 행으로 거르지 않는다
      if (room.asOf() != null || moneyCandidates.contains(room.roomRecordId())) {
        moneyLeft.read(room.roomRecordId(), memberId).stream()
            .map(left -> HomeMoney.of(room.roomRecordId(), left))
            .forEach(money::add);
      }
    }
    toAnswer.sort(ANSWER_ORDER);
    stale.sort(STALE_ORDER);
    return new HomeView(
        toAnswer, stale, money, roomViews.list(memberId, null, RoomViewService.DEFAULT_SIZE));
  }

  /** 진행 기록 대상(바뀐 상황 확인)이면 그 수리 건. 진행 기록이 없어졌으면 null(화면은 경과로 간다). */
  private RequestTarget parent(MemberRoom room, UUID memberId, RequestView request) {
    UUID id = request.target().id();
    Optional<UUID> repairCase =
        switch (request.target().kind()) {
          case PROGRESS_NOTE -> repairs.repairCaseOfProgressNote(room.roomRecordId(), memberId, id);
          // 금액 확인·지불 고친 내용 확인은 수리 상세의 지불 칸에서 답한다
          case PAYMENT -> payments.repairCaseOf(room.roomRecordId(), id);
          default -> Optional.empty();
        };
    return repairCase.map(caseId -> RequestTarget.of(TargetKind.REPAIR_CASE, caseId)).orElse(null);
  }
}
