import { ApiError } from "./errors"

// 실제 서버로 보내도 되는 API 목록. 06 4장 주소와 요청·응답 모양을 서버와 맞춰 연결을 마친 것만 적어요.
// 목록에 없는 요청은 서버로 보내지 않고 "아직 서버에 연결되지 않은 기능"으로 안내해요.
// 모양이 다른 요청이 서버에 가서 400·404가 나거나 잘못 기록되는 일을 막으려는 것이에요.
// 연결 작업(API 연동 PR)에서 기능을 하나 연결할 때마다 여기에 한 줄씩 더해요. 예: { method: "POST", path: /^\/api\/auth\/login$/ }
export const CONNECTED_APIS: readonly {
  method: "GET" | "POST"
  path: RegExp
}[] = [
  // 수리 건 상세와 그 버튼(06 4-6, REP-2~5·8, #179)
  { method: "GET", path: /^\/api\/repair-cases\/[^/]+$/ },
  // 호실의 수리 건 목록(06 4-6, #290)
  { method: "GET", path: /^\/api\/rooms\/[^/]+\/repair-cases$/ },
  {
    method: "POST",
    path: /^\/api\/repair-cases\/[^/]+\/(respond|supplement|start|request-close|confirm-close|not-yet|close-alone|cause-notes)$/,
  },
  { method: "POST", path: /^\/api\/cause-notes\/[^/]+\/respond$/ },
  // 하자 등록·사진 추가(06 4-6, REP-1·REP-7g). 사진은 아래 업로드 표로 먼저 올리고 표만 보내요
  { method: "POST", path: /^\/api\/rooms\/[^/]+\/repair-cases$/ },
  { method: "POST", path: /^\/api\/repair-cases\/[^/]+\/photos$/ },
  // 진행 상황 묻기·남기기·상황 변화 응답(06 4-6, REP-6, #367)
  {
    method: "POST",
    path: /^\/api\/repair-cases\/[^/]+\/(ask-progress|progress-notes)$/,
  },
  { method: "POST", path: /^\/api\/progress-notes\/[^/]+\/respond$/ },
  // 지불 기록·부담 제안·금액 응답(06 4-6, MONEY-1~3, #543). 버튼은 수리 건 상세 money의 availableActions로만 그려요
  {
    method: "POST",
    path: /^\/api\/repair-cases\/[^/]+\/(payments|proposals)$/,
  },
  { method: "POST", path: /^\/api\/payments\/[^/]+\/respond$/ },
  // 지불 보충하고 다시 확인 요청(06 4-6, MONEY-2b, #668). 버튼은 지불의 availableActions(supplement)로만 그려요
  { method: "POST", path: /^\/api\/payments\/[^/]+\/supplement$/ },
  // 고친 내용: 고치기·응답·다시 요청·거두기·모두 확인(06 4-6, REP-7, #345). 수리 건 내용과 지불(#668, 지불마다 corrections)이
  // 같은 주소를 써요. 점검 항목은 점검 상세가 서버 availableActions에 corrections를 주지 않아 버튼이 없어요
  { method: "POST", path: /^\/api\/corrections$/ },
  {
    method: "POST",
    path: /^\/api\/corrections\/[^/]+\/(respond|resubmit|withdraw)$/,
  },
  { method: "POST", path: /^\/api\/corrections\/accept-all$/ },
  // 호실 만들기·내 호실 목록·호실 상세(06 4-3, ROOM-1·2, #232)
  { method: "POST", path: /^\/api\/rooms$/ },
  { method: "GET", path: /^\/api\/rooms$/ },
  { method: "GET", path: /^\/api\/rooms\/[^/]+$/ },
  // 받은 초대·연결·거절(06 4-3, ROOM-5, #429). 같은 집 기록 합류(ROOM-6)는 아직 보내지 않아요.
  { method: "GET", path: /^\/api\/invitations$/ },
  { method: "POST", path: /^\/api\/invitations\/[^/]+\/(connect|reject)$/ },
  // 상대 초대·번호 고쳐 다시 초대(06 4-3, ROOM-4·LINK-4, #430). #370 "상대 초대 API" 활성화 조건 뒤에 켜요.
  // 버튼은 서버 availableActions의 invite·counterpart-phone이 있을 때만 보여요
  {
    method: "POST",
    path: /^\/api\/rooms\/[^/]+\/(invite|counterpart-phone)$/,
  },
  // 거주 종료·거주 종료 요청과 답(06 4-3, ROOM-9, #445). 버튼은 서버 availableActions가 있을 때만 보여요
  {
    method: "POST",
    path: /^\/api\/rooms\/[^/]+\/move-out(\/(confirm|reject))?$/,
  },
  // 공유 그만두기·다시 공유 미리보기·다시 공유하기(06 4-3, CONS-3, #314). 버튼은 서버 availableActions가 있을 때만 보여요
  {
    method: "POST",
    path: /^\/api\/rooms\/[^/]+\/(stop-sharing|resume-sharing)$/,
  },
  { method: "GET", path: /^\/api\/rooms\/[^/]+\/resume-sharing\/preview$/ },
  // 부위 목록·부위 더하기(06 4-3, ROOM-3, #356)
  { method: "GET", path: /^\/api\/rooms\/[^/]+\/parts$/ },
  { method: "POST", path: /^\/api\/rooms\/[^/]+\/parts$/ },
  // 부위 숨김·다시 보이기·켜고 끔(06 4-3, ROOM-3a·3b·3d, #456)
  {
    method: "POST",
    path: /^\/api\/rooms\/[^/]+\/parts\/[^/]+\/(hide|show|toggle)$/,
  },
  // 호실 경과(06 4장, REP-11, #359)
  { method: "GET", path: /^\/api\/rooms\/[^/]+\/timeline$/ },
  // 호실 기록 내려받기 목록과 사진 주소 받기(06 4장·4-5, DL-1·S-19, #321)
  { method: "GET", path: /^\/api\/rooms\/[^/]+\/download$/ },
  { method: "POST", path: /^\/api\/photos\/view-urls$/ },
  // 수리 건 사진의 링크 숨김·다시 공개·잘못 올림 표시·떼기(06 4-5, PHO-3·9, #543)와 개인정보 사진 지우기(PHO-5, 본문 없음).
  // 버튼은 사진 카드의 availableActions로만 그려요. [지우고 가린 사본 올리기](redactedUpload)는 아직 보내지 않아요.
  // 점검 항목 사진도 같은 주소로 서버 사진 ID를 보내요(링크 숨김·다시 공개·잘못 올림 표시·떼기 #733, 개인정보 사진 지우기)
  {
    method: "POST",
    path: /^\/api\/photos\/[^/]+\/(hide-on-link|show-on-link|mark-wrong|unmark-wrong|erase)$/,
  },
  // 사진 올리기: 업로드 표 받기(06 4-5, PHO-1, #365). S3에는 화면이 presigned POST로 직접 올려요
  { method: "POST", path: /^\/api\/rooms\/[^/]+\/upload-tickets$/ },
  // 입주 점검 시작·상세·확인 요청·항목 응답·남은 항목 모두 확인·보충·혼자 잠그기(06 4-7, INSP-1, #357·#504).
  // 점검 ID는 위 호실 경과에서 찾아요. 항목 더하기·부위 사진(사진은 업로드 표로, #857)도 연결했어요
  { method: "POST", path: /^\/api\/rooms\/[^/]+\/inspections$/ },
  { method: "GET", path: /^\/api\/inspections\/[^/]+$/ },
  {
    method: "POST",
    path: /^\/api\/inspections\/[^/]+\/(items|part-photos|request-confirm|confirm-all|lock-alone|finish)$/,
  },
  {
    method: "POST",
    path: /^\/api\/inspection-items\/[^/]+\/(respond|supplement)$/,
  },
  // 정산 열기·호실의 정산·정산 상세(06 4-8, SET-1, #442)
  { method: "POST", path: /^\/api\/rooms\/[^/]+\/settlement$/ },
  { method: "GET", path: /^\/api\/rooms\/[^/]+\/settlement$/ },
  { method: "GET", path: /^\/api\/settlements\/[^/]+$/ },
  // 보증금 금액 적기·정산 항목 직접 넣기·수리 건 후보 넣기·빼기 제안·바꾸기(06 4-8, SET-1·2, #607·#513)
  {
    method: "POST",
    path: /^\/api\/settlements\/[^/]+\/(deposit-proposals|items)$/,
  },
  {
    method: "POST",
    path: /^\/api\/settlement-items\/[^/]+\/(exclude|proposals)$/,
  },
  // 돈 안건의 동의·이견·거두기(06 4-6, 보증금·정산 항목·부담 공통). 안 ID는 서버 상세의 ID로 보내요.
  // 서버 ID를 모를 때 화면이 만든 자리표 안 ID는 http-records가 막아요
  {
    method: "POST",
    path: /^\/api\/proposals\/[^/]+\/(agree|dispute|withdraw)$/,
  },
  // 정산 끝내기 제안·확인·아직 안 끝났어요·혼자 끝내기(06 4-8, SET-5, #442). 버튼은 서버가 availableActions에 줄 때만 보여요.
  // 송금 기록·송금 응답(06 4-8, SET-4). 송금 금액·날짜 고치기는 POST /api/corrections로 보내요(정산 화면 송금 카드의 [고치기], #731)
  { method: "POST", path: /^\/api\/settlements\/[^/]+\/transfers$/ },
  { method: "POST", path: /^\/api\/settlement-transfers\/[^/]+\/respond$/ },
  {
    method: "POST",
    path: /^\/api\/settlements\/[^/]+\/finish(\/(confirm|not-yet|alone))?$/,
  },
  // 법정동 찾기·단계 선택(06 4-3, ROOM-1, #193)
  { method: "GET", path: /^\/api\/regions\/search$/ },
  { method: "GET", path: /^\/api\/regions$/ },
  // 로그인·재발급·로그아웃·내 정보(06 4-1, ACC-2·4)
  { method: "POST", path: /^\/api\/auth\/login$/ },
  { method: "POST", path: /^\/api\/auth\/refresh$/ },
  { method: "POST", path: /^\/api\/auth\/logout$/ },
  { method: "GET", path: /^\/api\/me$/ },
  // 바뀐 약관·확인 항목 다시 확인(06 4-1, CONS-4, #338)
  { method: "POST", path: /^\/api\/me\/agreements$/ },
  // 휴대폰 인증 문자·인증번호 확인·가입(06 4-1, ACC-1, #208)
  { method: "POST", path: /^\/api\/auth\/phone-verifications$/ },
  {
    method: "POST",
    path: /^\/api\/auth\/phone-verifications\/[^/]+\/verify$/,
  },
  { method: "POST", path: /^\/api\/auth\/signup$/ },
  // 내 정보 수정·문자 설정·비밀번호 변경·재설정(06 4-1, ACC-4·5·6, #416)
  { method: "POST", path: /^\/api\/me$/ },
  { method: "POST", path: /^\/api\/me\/password$/ },
  { method: "POST", path: /^\/api\/auth\/reset-password$/ },
  // 탈퇴·탈퇴 전 안내(06 4-1, KEEP-4c·4e, #432·#461·#464)
  { method: "POST", path: /^\/api\/me\/withdraw$/ },
  { method: "GET", path: /^\/api\/me\/withdraw-preview$/ },
  // 설정 공유 내역(06 4-2 `GET /api/me/sharing`, CONS-2·3, #747). 읽기 전용, 버튼은 #314에서 더해요
  { method: "GET", path: /^\/api\/me\/sharing$/ },
  // 서비스 안 알림 목록·읽음(06 4-1, NOTI-7, #473·#507). 목록을 받는 것은 읽음이 아니고, 알림을 열 때만 한 건씩 읽음을 보내요.
  // 안 읽은 수(unread-count)는 화면이 목록에서 세므로 아직 부르지 않아요
  { method: "GET", path: /^\/api\/me\/notifications$/ },
  { method: "POST", path: /^\/api\/me\/notifications\/[^/]+\/read$/ },
  // 회원 문자 링크 열기(06 4-1 `POST /api/me/notices/{id}/open`, NOTI-3c, #533·#548). `/r/` 화면이 로그인 뒤에만 불러요
  { method: "POST", path: /^\/api\/me\/notices\/[^/]+\/open$/ },
  // 확인할 것 목록·모은 문자의 남은 한 건을 그린 뒤 열람 적기(06 4-1 `POST /api/rooms/{id}/requests/shown`, #678)
  { method: "POST", path: /^\/api\/rooms\/[^/]+\/requests\/shown$/ },
  // 홈 1단계(06 4-2 `GET /api/me/home`, #369·#510): 내가 답할 것은 기록 화면을 여는 카드로 보여요(http-answers)
  { method: "GET", path: /^\/api\/me\/home$/ },
  // 가입 전 링크 열람(06 4-4 `POST /api/public/links/view`, S-16, #303)
  { method: "POST", path: /^\/api\/public\/links\/view$/ },
  // 문자 그만 받기(06 4-4 `POST /api/public/links/stop`, NOTI-8a, #531)
  { method: "POST", path: /^\/api\/public\/links\/stop$/ },
  // 보낸 쪽 통지 상태 한 줄과 다시 보내기(06 4-9, NOTI-4·6b, #536). 버튼은 줄의 resend가 있을 때만 보여요
  { method: "GET", path: /^\/api\/rooms\/[^/]+\/sent-requests$/ },
  { method: "POST", path: /^\/api\/notices\/[^/]+\/resend$/ },
]

export const NOT_CONNECTED_MESSAGE = "아직 서버에 연결되지 않은 기능이에요."

export function isConnected(method: "GET" | "POST", path: string) {
  const bare = path.split("?")[0]
  return CONNECTED_APIS.some((a) => a.method === method && a.path.test(bare))
}

// 아직 연결 전인 행동의 대표 주소(06 4장). 위 목록에 있을 때만 쓸 수 있어요. 화면이 버튼을 누르기 전에 "준비 중"을 고를 때 써요
export const READY = {
  invite: () => isConnected("POST", "/api/rooms/_/invite"),
  payments: () => isConnected("POST", "/api/repair-cases/_/payments"),
  proposals: () => isConnected("POST", "/api/repair-cases/_/proposals"),
}

export const notConnected = () =>
  new ApiError({
    status: 0,
    code: "NOT_CONNECTED",
    detail: NOT_CONNECTED_MESSAGE,
  })
