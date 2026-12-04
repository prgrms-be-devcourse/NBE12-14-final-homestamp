import type { Notice } from "@/data/demo"
import type { DetailTab } from "@/features/repair/repair-detail"
import { answerRecordName } from "@/lib/answer-cards"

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

// 알림을 눌러 수리 건 상세를 열 때 처음 보일 탭. 사유가 있는 칸으로 바로 가요(#931 알려 줌).
// 원인 설명 응답은 진행·이력(원인 설명 카드), 수리비 나누기 안 이견은 수리비. 그 밖에는 없음(하자 기록)
export function noticeDetailTab(
  topic: string | undefined,
): DetailTab | undefined {
  if (topic === "CAUSE_NOTE_ANSWERED") return "progress"
  if (topic === "REPAIR_COST_DISPUTED") return "money"
  return undefined
}

// 알림 줄의 기록 이름. 확인할 일 줄(#913 answerRecordName)과 같은 규칙으로 화면이 받아 둔 수리 건에서만 찾아요.
// repairId는 toNotice가 대상(수리 건) 또는 부모(수리 건)로 정한 것이라, 서버가 대상·부모를 비운 줄(볼 수 없음·공유 중단 제한·
// 지워진 대상)이나 받아 둔 목록에 없는 건(공유 중단 뒤 안 보이는 건 등)은 이름 없이 둬요. 목록 API에는 이름이 없어요(06 NOTI-7, #116)
export function noticeRecordName(
  n: Pick<Notice, "roomId" | "repairId">,
  repairs: readonly { id: string; title: string }[],
): string | undefined {
  if (!n.roomId || !n.repairId) return undefined
  return answerRecordName(
    { targetKind: "REPAIR_CASE", targetId: n.repairId },
    repairs,
  )
}
