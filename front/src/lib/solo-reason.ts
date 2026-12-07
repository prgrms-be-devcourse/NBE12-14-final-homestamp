// 서버가 미확인 때 정한 혼자 진행 이유(05 response_request.solo_reason, 06 soloReason)와 그 화면 말.
// 03 4장 "'확인 없음' 화면 표시"·03 1-4 "연결 전 상대": "○○ 님 확인 없음 · 이유". 지금 연결 상태로 다시 정하지 않고 서버 값을 그대로 써요(#868)
export type ServerSoloReason =
  | "UNCONFIRMED"
  | "OPTED_OUT"
  | "COUNTERPART_WITHDRAWN"
  | "SHARING_STOPPED"
  | "SMS_UNDELIVERED"
  | "NOT_CONNECTED"
  | "NO_COUNTERPART"

// lib/repair-rules의 soloReasonText와 같은 말이에요
export const SOLO_REASON_TEXT: Record<ServerSoloReason, string> = {
  UNCONFIRMED: "72시간 동안 답이 오지 않았어요",
  OPTED_OUT: "문자를 그만 받기로 했어요",
  COUNTERPART_WITHDRAWN: "탈퇴했어요",
  SHARING_STOPPED: "공유를 그만뒀어요",
  // 다시 보낸 문자까지 전달을 확인하지 못함(업체가 확인한 실패와 3일까지 결과 모름 포함). 받지 않았다는 확정이 아니에요(decisions 2026-12-07)
  SMS_UNDELIVERED: "다시 보낸 문자까지 전달을 확인하지 못했어요",
  NOT_CONNECTED: "당시 연결 전이었어요",
  NO_COUNTERPART: "아직 상대를 초대하기 전이에요",
}

// 이유의 화면 말. 없거나 이 앱이 모르는 값이면 undefined(부르는 쪽이 기존 문구를 써요)
export const soloReasonLabel = (r: string | null | undefined) =>
  r && r in SOLO_REASON_TEXT
    ? SOLO_REASON_TEXT[r as ServerSoloReason]
    : undefined

// 답을 기다린 상대가 시간이 지나 답하지 않은 것(UNCONFIRMED)과 다른 이유인지. 다른 이유면 "72시간"을 말하지 않아요
export const isOtherSoloReason = (r: string | null | undefined) =>
  soloReasonLabel(r) !== undefined && r !== "UNCONFIRMED"
