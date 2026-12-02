package com.chilsuitjo.back.room.dto;

import java.util.List;
import java.util.UUID;

/**
 * 이 회원이 탈퇴하면 영향받는 호실(06 KEEP-4e, #461). 내 자리가 연결됨·공유 중단인 호실을 {@code WithdrawalFate}로 나눠 센 값이고, 한
 * 호실은 한 칸에만 든다. 다른 도메인과 주고받는 값이다.
 *
 * @param sharedRoomIds 공동 기록이라 가려서 남는 호실(KEEP-4b). 호실 ID 순(탈퇴가 호실을 잠그는 순서와 같음)
 * @param unsettledSharedRoomIds {@code sharedRoomIds} 가운데 정산 완료가 아닌 호실. 진행 중인 건을 셀 범위다
 * @param counterparts {@code sharedRoomIds}의 상대 회원 수. 같은 사람이 여러 호실에 있으면 한 번만 센다
 * @param soloRooms 혼자 쓴 기록이라 바로 지워지는 호실 수(KEEP-4a, 합류 전 기록 포함)
 * @param deletedOnBothWithdrawn 상대가 이미 탈퇴해 바로 지워지는 호실 수(03 6-4 "양쪽 다 탈퇴")
 * @param unseenRecords {@code sharedRoomIds}에서 내가 지금 공유를 그만둔 뒤 남겨 탈퇴하면 지워지는 기록 수({@code
 *     WithdrawalUnseen}, KEEP-4e·4g)
 * @param revealedRecords {@code sharedRoomIds}에서 상대가 지금 공유를 그만둔 동안 내가 남겨 탈퇴하면 함께 만든 기록으로 남고 상대에게
 *     보이는 기록 수({@code WithdrawalReveal}, KEEP-4e·4h)
 */
public record WithdrawalImpact(
    List<UUID> sharedRoomIds,
    List<UUID> unsettledSharedRoomIds,
    int counterparts,
    int soloRooms,
    int deletedOnBothWithdrawn,
    int unseenRecords,
    int revealedRecords) {

  public WithdrawalImpact {
    sharedRoomIds = List.copyOf(sharedRoomIds);
    unsettledSharedRoomIds = List.copyOf(unsettledSharedRoomIds);
  }
}
