import type { Notice } from "@/data/demo"

// 알림을 눌렀을 때 갈 곳(S-04 → 기록). 계정 알림은 내 계정 창, 수리 건(또는 상위 수리 건, #801)이 있으면 그 상세,
// 거주 종료 안내는 퇴거·정산 화면([정산 보기], 정산 완료 뒤에는 보기만, #821), 그 밖에는 호실 경과예요
export type NoticeDestination =
  | { page: "account" }
  | { page: "detail"; roomId: string; repairId: string }
  | { page: "checkout" | "timeline"; roomId: string }

export function noticeDestination(
  n: Pick<Notice, "roomId" | "repairId" | "topic">,
): NoticeDestination {
  if (!n.roomId) return { page: "account" }
  if (n.repairId)
    return { page: "detail", roomId: n.roomId, repairId: n.repairId }
  if (n.topic === "RESIDENCE_ENDED")
    return { page: "checkout", roomId: n.roomId }
  return { page: "timeline", roomId: n.roomId }
}
