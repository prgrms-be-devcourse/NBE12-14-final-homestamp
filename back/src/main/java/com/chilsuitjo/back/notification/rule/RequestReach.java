package com.chilsuitjo.back.notification.rule;

import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * 지금 상대에게 이 종류의 확인 요청을 물을 수 있나(#314 선행 계약 1, A·B·D 동의). 순수 함수이고 {@code WaitService.canAsk}가 호실을 잠근
 * 뒤 읽은 값을 넘긴다. 행동을 막는 판단({@link RoomParties#canOpen}, 호실 단계)과 다르다: 물을 수 없어도 그 행동(사실 기록)은 남고 요청만 열지
 * 않는다.
 *
 * <ul>
 *   <li>호실 단계: {@link RequestOpening}
 *   <li>공유 중단: 어느 쪽이든 제한이 살아 있으면 묻지 않는다. 그만둔 사람도 답하는 거주 종료 요청({@code END_REQUEST})만 예외다(03 B)
 *   <li>받을 자리: 링크로 볼 수 있는 종류(하자 확인·종료 확인·점검 확인)는 연결된 상대와 초대된 상대(03 1-4 "연결 전 상대" ①), 그 밖의 종류(돈
 *       안건·지불 금액·반환 수령·고친 내용·정산 끝내기 등)는 연결된 상대만(불변식 20). 탈퇴·거절·상대 없음은 묻지 않는다
 * </ul>
 */
public final class RequestReach {

  /** 초대된(연결 전) 상대에게도 링크로 묻는 종류(03 1-4 "연결 전 상대" ①). */
  private static final Set<RequestKind> LINK_KINDS =
      EnumSet.of(
          RequestKind.DEFECT_CONFIRM, RequestKind.CLOSE_CONFIRM, RequestKind.INSPECTION_CONFIRM);

  private RequestReach() {}

  public static boolean canAskNow(RoomParties parties, RequestKind kind) {
    Objects.requireNonNull(parties, "parties");
    Objects.requireNonNull(kind, "kind");
    if (!parties.canOpen(kind)) {
      return false;
    }
    if (blockedBySharingStop(parties, kind)) {
      return false;
    }
    return receives(parties.counterpart(), kind);
  }

  /**
   * 공유 중단 때문에 이 종류를 지금 묻거나 이어 갈 수 없나: 어느 쪽이든 제한이 살아 있으면 막고, 그만둔 사람도 답하는 거주 종료 요청({@code
   * END_REQUEST})만 예외다(03 B). 여는 것({@link #canAskNow})·재통지·미확인 처리가 같은 규칙을 쓴다(#603 D 답).
   */
  public static boolean blockedBySharingStop(RoomParties parties, RequestKind kind) {
    Objects.requireNonNull(parties, "parties");
    Objects.requireNonNull(kind, "kind");
    return kind != RequestKind.END_REQUEST
        && (parties.mySharingStoppedApplies() || parties.counterpartSharingStoppedApplies());
  }

  /** 받을 자리가 이 종류를 받을 수 있는 상태인가. */
  static boolean receives(PartyFacts counterpart, RequestKind kind) {
    return switch (counterpart.presence()) {
      case CONNECTED -> true;
      case INVITED -> LINK_KINDS.contains(kind);
      case EMPTY, NUMBER_ONLY, REJECTED, WITHDRAWN -> false;
    };
  }

  /**
   * 받을 사람이 다시 오지 않아 이 호실에서 새 요청을 만들면 안 되는가(탈퇴, 03 L "돌아오지 않는다"). {@code WaitService.open}이 부르는 쪽이
   * 거르지 않았어도 요청을 만들지 않는 데 쓴다(#314). 상대 없음·거절은 다시 초대되면 초대 경로가 그 요청에 통지를 붙이므로 여기 들지 않는다.
   */
  public static boolean receiverGone(RoomParties parties) {
    return Objects.requireNonNull(parties, "parties").counterpart().withdrawn();
  }
}
