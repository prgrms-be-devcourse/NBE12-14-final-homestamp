package com.chilsuitjo.back.auth.dto;

/**
 * 탈퇴 전 안내 응답({@code GET /api/me/withdraw-preview}, 06 KEEP-4e, #461). 한 호실은 앞의 세 호실 칸 중 하나에만 든다.
 *
 * @param sharedRooms 함께 쓴 기록이 가려서 남는 호실 수(KEEP-4b)
 * @param counterparts 그 호실들의 상대 수. 같은 사람은 한 번만 센다
 * @param soloRooms 혼자 쓴 기록이라 바로 지워지는 호실 수(KEEP-4a, 합류 전 기록 포함)
 * @param deletedOnBothWithdrawn 상대도 이미 탈퇴해 바로 지워지는 호실 수(03 6-4 "양쪽 다 탈퇴")
 * @param openRepairs 진행 중인 수리 건 수. {@code sharedRooms} 가운데 정산 완료가 아닌 호실에서, 수리 건 목록과 같은 보이는 상태가 처리
 *     완료가 아닌 건(종료 확인 대기 포함)
 * @param unseenRecords {@code sharedRooms}에서 내가 지금 공유를 그만둔 뒤 남긴 기록 수. 상대가 본 적이 없어 탈퇴하면
 *     지워진다(KEEP-4g, 단위는 행동 수, #775 ②와 같은 규칙)
 * @param revealedRecords {@code sharedRooms}에서 상대가 지금 공유를 그만둔 동안 내가 남긴 기록 수. 탈퇴하면 함께 만든 기록으로 남고
 *     상대에게 보인다(KEEP-4h, 탈퇴 알림 "이제 보여요"와 같은 규칙)
 */
public record WithdrawPreview(
    int sharedRooms,
    int counterparts,
    int soloRooms,
    int deletedOnBothWithdrawn,
    int openRepairs,
    int unseenRecords,
    int revealedRecords) {}
