package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.rule.RequestKind;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 응답 요청 읽기 전용 조회(#266). 다른 도메인이 수리 목록·상세·홈에서 "누구의 답을 기다리는 요청이 있고 어떤 상태인가"를 보여 줄 때 쓴다. 요청을 바꾸는 일은
 * {@link WaitService}이고, 이 포트는 아무것도 바꾸지 않는다.
 *
 * <p>보는 사람이 그 요청을 볼 수 있는지(03 3-1 보이는 범위)는 검사하지 않는다. 부르는 쪽이 먼저 확인한다({@code ResponseRequestLookup}과
 * 같은 원칙). 지금 답할 수 있는지도 각 도메인의 행동 규칙이 정한다.
 */
public interface WaitQuery {

  /**
   * 호실에서 이 측이 답할 요청(요청한 측이 {@code answeringSide}의 상대) 중 열린 것({@code WAITING}·{@code UNCONFIRMED})
   * 전부. 다른 호실의 요청은 들어가지 않는다. 순서는 보장하지 않는다. 없으면 빈 목록.
   *
   * <p>호실 단위라 모든 종류·대상이 섞여 나온다. 화면에 담을 종류·대상(예: 06 4-6 수리 목록 {@code waiting}은 그 수리 건과 그 건의 진행 상황
   * 대상만, 금액 확인 제외)은 부르는 쪽이 고른다.
   */
  List<RequestView> awaiting(UUID roomRecordId, PartySide answeringSide);

  /**
   * 여러 호실의 {@link #awaiting}을 한 번에 읽는다(홈, #679). 키는 호실, 값은 그 호실에서 답할 측이다. 결과는 넘긴 호실마다 하나씩(없으면 빈
   * 목록)이고, 호실마다의 내용은 {@link #awaiting}과 같다. 기본 구현은 호실마다 부른다.
   */
  default Map<UUID, List<RequestView>> awaitingIn(Map<UUID, PartySide> answeringSides) {
    Map<UUID, List<RequestView>> result = new HashMap<>();
    answeringSides.forEach((room, side) -> result.put(room, awaiting(room, side)));
    return result;
  }

  /**
   * 대상 하나·종류 하나에서 가장 최근에 만든 요청(닫힌 것 포함). 대상 ID가 한 호실의 기록이라 호실 범위는 대상으로 정해진다. 요청이 없으면 빈 값.
   *
   * @throws IllegalArgumentException {@code INSPECTION_CONFIRM}(한 점검에 두 방향이 있을 수 있어 "가장 최근 하나"가
   *     정해지지 않음)
   */
  Optional<RequestView> latest(RequestKind kind, RequestTarget target);

  /**
   * 한 점검에서 한 측이 요청한 점검 확인({@code INSPECTION_CONFIRM}) 중 가장 최근에 만든 것(닫힌 것 포함). 점검 확인은 방향이 둘이라 {@link
   * #latest} 대신 요청한 측까지 받는다. 요청이 없으면 빈 값.
   *
   * <p>예: 그 방향의 마지막 요청이 공유 중단으로 닫혔는지 보고 다시 공유한 뒤 [확인 요청]을 다시 열지 정한다(#314 Q6).
   */
  Optional<RequestView> latestInspectionConfirm(UUID inspectionId, PartySide requestedBySide);

  /**
   * 거주 종료가 닫은 확인 요청 가운데 한 측이 요청했던 것의 수(거주 종료 안내 "기다리던 확인 요청 N건은 거주 종료로 닫혔어요", 03 A 204, 08 부록, #821
   * A 7334773263). 종류는 하자 확인·진행 상황 묻기·상황 변화 확인 셋이고, 같은 거주 종료가 닫은 거주 종료 요청 자체와 수리 종료 확인은 빼요({@link
   * #ROOM_ENDED_NOTICE_KINDS}).
   *
   * <p>지금 행으로 다시 세도 그때 결과와 같다: 거주 종료는 호실마다 한 번이고 되돌리지 않아 {@code ROOM_ENDED}로 닫힌 줄은 모두 그 거주 종료의 것이고,
   * 닫힌 요청은 다시 열리지 않는다. 요청이 가리키는 기록은 FK로 지워지지 않고(V1, {@code ON DELETE} 없음) 탈퇴 파기(V37·V43·V45)는 요청이
   * 걸린 초안을 남긴다. 줄이 사라지는 호실 삭제 때는 알림도 같이 지워진다. 한 측 자리에는 한 회원만 연결되어 측으로 세도 사람별 수와 같다(#821 A
   * 7334886772).
   */
  int closedByRoomEnd(UUID roomRecordId, PartySide requestedBySide);

  /** {@link #closedByRoomEnd}가 세는 종류(03 A 204). */
  Set<RequestKind> ROOM_ENDED_NOTICE_KINDS =
      Set.of(RequestKind.DEFECT_CONFIRM, RequestKind.PROGRESS_CHECK, RequestKind.SITUATION_CHECK);
}
