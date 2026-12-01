import type { SharingEvent, SharingRoom } from "@/api/auth"

// 06 S-18 "공유 내역" 문구(CONS-2·3, #747). 읽기 전용이라 버튼 문구는 없어요(#314에서 더해요)
export const SHARING_EMPTY_MESSAGE = "공유에 동의한 호실이 없어요."
export const SHARING_LOAD_FAILED = "공유 내역을 불러오지 못했어요."

const KST = new Intl.DateTimeFormat("ko-KR", {
  timeZone: "Asia/Seoul",
  year: "numeric",
  month: "long",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
})
// 서버 시각을 한국 시각으로 보여요(2026년 12월 1일 오후 02:05)
export function sharingAt(at: string) {
  return KST.format(new Date(at))
}

const SIDE_LABEL = { TENANT: "세입자 쪽", LANDLORD: "집주인 쪽" } as const

// 호실 이름 줄: "테스트동 302호 · 세입자 쪽"
export function sharingRoomTitle(room: SharingRoom) {
  return `${room.region.dong} ${room.alias} · ${SIDE_LABEL[room.mySide]}`
}

// 지금 공유 상태 한 줄. 상대가 그만둔 것은 시각 없이 상태만 알려요(06 4-2)
export function sharingStatusLine(room: SharingRoom) {
  if (room.joinedAway) return "합치기 전 내 기록이에요. 읽기만 할 수 있어요"
  if (room.myStatus === "SHARING_STOPPED")
    return room.sharingStoppedAt
      ? `공유를 그만뒀어요 · ${sharingAt(room.sharingStoppedAt)}`
      : "공유를 그만뒀어요"
  switch (room.counterpartStatus) {
    case "CONNECTED":
      return "상대와 함께 보고 있어요"
    case "SHARING_STOPPED":
      return "상대가 공유를 그만뒀어요"
    case "INVITED":
      return "상대가 아직 연결하지 않았어요"
    case "REJECTED":
      return "상대가 초대를 거절했어요"
    case "WITHDRAWN":
      return "상대가 탈퇴했어요"
    default:
      return "보여 줄 상대가 없어요"
  }
}

export interface SharingHistoryLine {
  key: string
  at: string
  text: string
}

// 이력 줄. 다시 공유하기는 한 요청에 RESUME_SHARING과 SHARE_CONSENT가 같은 시각으로 남아서 한 줄로 합쳐요
export function sharingHistoryLines(events: SharingEvent[]) {
  const lines: SharingHistoryLine[] = []
  events.forEach((e, i) => {
    const prev = events[i - 1]
    if (
      e.type === "SHARE_CONSENT" &&
      prev?.type === "RESUME_SHARING" &&
      prev.at === e.at
    ) {
      lines[lines.length - 1].text = `다시 공유했어요${version(e)}`
      return
    }
    lines.push({ key: `${i}`, at: sharingAt(e.at), text: eventText(e) })
  })
  return lines
}

const version = (e: SharingEvent) =>
  e.consentVersion ? ` · 동의 문구 ${e.consentVersion}` : ""

function eventText(e: SharingEvent) {
  switch (e.type) {
    case "SHARE_CONSENT":
      return `공유에 동의했어요${version(e)}`
    case "STOP_SHARING":
      return "공유를 그만뒀어요"
    case "RESUME_SHARING":
      return "다시 공유했어요"
  }
}
