import type { WithdrawPreview } from "@/api/auth"

// 06 S-18 탈퇴 칸·03 6-4 문구
export const SOLO_PURGE_NOTE =
  "혼자 남긴 기록은 탈퇴하면 바로 보이지 않고 5일 안에 파기해요."
export const SHARED_KEEP_NOTE =
  "함께 만든 기록은 상대의 기록이기도 해서 보관 기간까지 남을 수 있어요. 삭제·처리정지 요구는 별도로 검토해요."
export const DOWNLOAD_NOTE =
  "내려받기는 호실마다 해요. 내 호실 목록에서 호실을 골라 받아 주세요."
export const NO_ROOM_IMPACT_MESSAGE = "탈퇴해도 영향받는 호실이 없어요."
// 탈퇴에 성공한 뒤 로그인 전 화면에 보여요
export const WITHDRAWN_MESSAGE = "탈퇴했어요."
export const WITHDRAW_NEEDS_PREVIEW_MESSAGE =
  "탈퇴 전 안내를 불러온 뒤 탈퇴할 수 있어요."
// 탈퇴하면 함께 쓴 호실의 상대에게 서비스 안 알림이 가요(06 KEEP-4b·4e, 03 6-4)
export const WITHDRAW_NOTIFY_NOTE =
  "탈퇴하면 연결된 상대에게 서비스 안 알림이 가요."
export const WITHDRAW_CONFIRM_MESSAGE =
  "정말 탈퇴할까요? 탈퇴하면 되돌릴 수 없어요."
export const WITHDRAW_PASSWORD_REQUIRED = "비밀번호를 넣어 주세요."
export const WITHDRAW_PASSWORD_MISMATCH = "비밀번호가 맞지 않아요."

// 0인 칸은 숨겨요(#464). 호실은 한 칸에만 세어 와서 줄끼리 겹치지 않아요(#461)
export function withdrawPreviewLines(p: WithdrawPreview): string[] {
  const lines: string[] = []
  if (p.sharedRooms > 0)
    lines.push(
      `함께 쓴 기록이 남는 호실 ${p.sharedRooms}개 · 상대 ${p.counterparts}명`,
    )
  if (p.soloRooms > 0)
    lines.push(`혼자 쓴 기록이라 바로 숨겨지는 호실 ${p.soloRooms}개`)
  if (p.deletedOnBothWithdrawn > 0)
    lines.push(`상대도 탈퇴해 바로 숨겨지는 호실 ${p.deletedOnBothWithdrawn}개`)
  if (p.openRepairs > 0) lines.push(`진행 중인 수리 ${p.openRepairs}건`)
  // 공유를 그만둔 동안의 기록(06 KEEP-4e, 03 6-4). 상대가 여럿일 수 있어 이름 없이 "상대"로 써요(#314 7311473259)
  if ((p.unseenRecords ?? 0) > 0)
    lines.push(
      `공유를 그만둔 동안 남긴 기록 ${p.unseenRecords}건은 상대가 본 적이 없어 지워져요`,
    )
  if ((p.revealedRecords ?? 0) > 0)
    lines.push(
      `상대가 공유를 그만둔 동안 남긴 기록 ${p.revealedRecords}건은 함께 만든 기록으로 남고, 탈퇴하면 상대에게도 보여요`,
    )
  return lines
}
