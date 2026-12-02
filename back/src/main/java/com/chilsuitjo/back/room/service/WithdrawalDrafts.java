package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import java.util.List;
import java.util.UUID;

/**
 * 탈퇴 때 지울 초안 머리를 고르는 창구(05 2-10 ①, #775 1번). 머리({@code first_shown_at})를 가진 도메인이 각자 구현하고, {@code
 * room}이 탈퇴 저장({@link RoomWithdrawalService#leave}) 안에서 모든 구현을 불러 삭제 대상 목록({@code
 * state.withdrawal_purge_target})에 넣는다. {@link ShownOnWithdrawal}과 같은 이유로 {@code room}이 인터페이스를 둔다.
 *
 * <p>구현: {@code inspection}(A, {@code INSPECTION}), {@code repair_case}(B, {@code REPAIR_CASE}),
 * {@code payment}(C, {@code PAYMENT}).
 *
 * <p>공동 기록 호실(상대가 연결된 적 있음)에서만, {@link ShownOnWithdrawal}이 보이게 될 머리를 채운 <b>뒤</b> 부른다. 그래서 여기서 고르는
 * 것은 "탈퇴하는 측이 만들었고 아직 {@code first_shown_at}이 없는 머리"뿐이다. 지울지는 삭제 작업이 V37 함수로 다시 확인한다(다른 기록이 가리키면
 * 남김, KEEP-4j). 읽기만 한다.
 */
public interface WithdrawalDrafts {

  /** 이 구현이 고르는 머리 종류. */
  TargetKind kind();

  /**
   * @param roomRecordId 잠근 호실
   * @param withdrawerSide 탈퇴하는 측
   * @return 그 측이 만들었고 아직 보인 적 없는 머리 ID
   */
  List<UUID> draftsOf(UUID roomRecordId, PartySide withdrawerSide);
}
