import type { SharingRoom } from "@/api/auth"

// 정산 자동 마감 예고(AUTOCLOSE_SOON)의 [다시 공유하기](03 A·B, 06 KEEP-2b·CONS-3, #537).
// 보일지는 알림이 아니라 지금 서버 판단으로 정해요: 설정 공유 내역(GET /api/me/sharing)의 그 호실 availableActions에
// resume-sharing이 있을 때만(공유를 그만둔 본인·다시 공유할 수 있음, 호실 상세와 같은 판단), 정산 완료 호실은 빼요.
// 미리보기·동의 창과 저장은 호실 홈·설정과 같은 SharingButtons·resume을 그대로 써요
// 값은 그 호실에서 내 측(동의 창의 "함께 볼 사람"을 고를 때 써요)
export function resumableRooms(
  rooms: readonly SharingRoom[],
): Map<string, SharingRoom["mySide"]> {
  return new Map(
    rooms
      .filter(
        (r) =>
          r.roomStatus !== "SETTLED" &&
          (r.availableActions?.includes("resume-sharing") ?? false),
      )
      .map((r) => [r.roomId, r.mySide] as const),
  )
}
