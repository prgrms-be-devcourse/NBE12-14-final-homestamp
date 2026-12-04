// 상세 조회 응답의 availableActions(06-요구사항-명세 4장 '할 수 있는 행동').
// 서버가 지금 이 사람이 누를 수 있는 행동만 주고, 화면은 이 목록에 있는 버튼만 그려요(08 0장 원칙 6).
// 이름은 API 주소의 끝 단어와 같아요(예: POST /api/repair-cases/{id}/start → "start").

// 수리 건(S-12, GET /api/repair-cases/{id})
export type RepairAction =
  | "respond" // 하자 응답(맞아요 / 아니에요 · 더 필요해요)
  | "supplement" // 보충하고 다시 확인 요청
  | "start" // 수리 시작
  | "request-close" // 종료 요청
  | "confirm-close" // 종료 확인(혼자 종료된 건을 늦게 확인하는 것도 같은 행동)
  | "not-yet" // 아직 안 됐어요
  | "close-alone" // 혼자 종료
  | "reopen" // 다시 열기
  | "photos" // 사진 추가(수리 후 사진 포함)
  | "cause-notes" // 원인 설명 남기기·동의/이견(거주 중)
  | "ask-progress" // 진행 상황 묻기(시작 전·처리 중, 7일에 한 번)
  | "progress-notes" // 진행 상황 남기기(+ 상황이 바뀌었어요)
  | "corrections" // 고치기
  | "recur" // 같은 곳 재발 · 새 수리 건

// 사진 하나(06 4-5 PhotoCard.availableActions, POST /api/photos/{id}/…). 올린 사람에게만 와요
export type PhotoAction =
  | "hide-on-link" // 링크에서 숨김(PHO-3)
  | "show-on-link" // 링크에 다시 공개
  | "mark-wrong" // 잘못 올린 사진 표시(PHO-9)
  | "unmark-wrong" // 잘못 올린 사진 표시 떼기
  | "erase" // 개인정보 사진 지우기(PHO-5): 파일만 지우고 되돌릴 수 없어요. 흔적은 남아요(불변식 16)

// 지불 하나(수리 건 상세 응답 안의 지불마다, POST /api/payments/{id}/respond · /supplement, POST /api/corrections)
export type PaymentAction =
  | "respond" // 금액 응답(맞아요 / 아니에요 · 더 필요해요)
  | "supplement" // 보충하고 다시 확인 요청
  | "corrections" // 금액 고치기

// 점검 하나(S-14, GET /api/inspections/{id}). 입주일이 비어 있으면 시작할 때 입주일을 함께 보내요(POST /api/rooms/{id}/inspections).
export type InspectionAction =
  | "start" // 입주일을 받아 점검 시작
  | "items" // 하자 항목 남기기 · 빠뜨린 하자 더하기(POST /api/inspections/{id}/items)
  | "part-photos" // 부위 사진 남기기(POST /api/inspections/{id}/part-photos, #857)
  | "request-confirm" // 확인 요청
  | "confirm-all" // 남은 항목 모두 맞아요(하자 기록 없음 확인 포함)
  | "finish-alone" // 상대 없이 혼자 마치기(06 4장 API 표에는 아직 없음)
  | "lock-alone" // 확인 요청 중 상대 사정으로 혼자 잠그기(POST /api/inspections/{id}/lock-alone, INSP-1g)
  | "finish" // 퇴거 점검 마침: 세입자는 거주 종료, 집주인은 거주 종료 요청(POST /api/inspections/{id}/finish, INSP-3)

// 점검 항목 하나(POST /api/inspection-items/{id}/respond · /supplement, POST /api/corrections)
export type InspectionItemAction =
  | "respond" // 항목 응답(맞아요 / 아니에요 · 더 필요해요)
  | "supplement" // 보충하고 다시 확인 요청
  | "corrections" // 고치기
  | "photos" // 사진 추가

// 고친 내용 하나(POST /api/corrections/{id}/respond · /resubmit · /withdraw)
export type CorrectionAction =
  | "respond" // 고친 내용 응답(맞아요 / 아니에요 · 더 필요해요)
  | "resubmit" // 사진 더해서 다시 요청
  | "withdraw" // 거두기

// 정산(S-15, GET /api/settlements/{id})
export type SettlementAction =
  | "deposit-proposals" // 보증금 금액 적기 · [바꾸기]
  | "deposit-agree" // 상대가 적은 보증금에 [맞아요](돈 안건 장치 /proposals/{id}/agree)
  | "deposit-dispute" // [아니에요 · 다른 금액](/proposals/{id}/dispute)
  | "items" // [+ 항목 추가]
  | "transfers" // 송금 기록
  | "finish" // 정산 끝내기 제안
  | "finish-confirm" // 정산 끝내기 확인(/finish/confirm)
  | "finish-not-yet" // 아직 안 끝났어요(/finish/not-yet, 사유)
  | "finish-alone" // 72시간 답이 없을 때 혼자 끝내기(/finish/alone)

// 정산 항목 하나(돈 안건 장치 /proposals/{id}/…, /settlement-items/{id}/…)
export type SettlementItemAction =
  | "agree" // [동의]
  | "dispute" // [아니에요 · 다른 안](사유, 다른 안은 선택)
  | "withdraw" // 답 전 내 제안 거두기
  | "proposals" // [바꾸기](직접 넣은 항목만)
  | "exclude" // 빼기 제안
  | "exclude-agree" // 빼기 제안에 동의
  | "exclude-dispute" // 빼기 제안에 동의하지 않음
  | "exclude-withdraw" // 내 빼기 제안 거두기

// 정산 송금 하나(POST /api/settlement-transfers/{id}/respond, 금액·날짜 고치기는 POST /api/corrections)
export type TransferAction =
  | "respond" // 받았어요·맞아요 / 더 필요해요 / 금액이 달라요
  | "corrections" // 고치기(기록한 측, SET-4c·4d)

// 호실 기록(S-06, GET /api/rooms/{id})
export type RoomAction =
  | "invite" // 상대 초대(호실을 만든 측)
  | "counterpart-phone" // 초대 전 상대 번호 고치기
  | "parts" // 부위 더하기·숨김·다시 보이기·켜고 끔(POST /api/rooms/{id}/parts…, 06 4-3, #456)
  | "repair-cases" // 하자 등록(거주 중)
  | "inspections" // 입주 점검 시작만(POST /api/rooms/{id}/inspections, kind MOVE_IN). 퇴거 점검 시작은 들지 않아요(06 4-3, #357)
  | "move-out" // 세입자: 거주 종료 / 집주인: 거주 종료 요청
  | "move-out-confirm" // 집주인의 요청에 [맞아요](서버 이름 confirm, http-rooms가 바꿔요)
  | "move-out-reject" // [아직 살고 있어요](서버 이름 reject)
  | "stop-sharing" // 공유 그만두기(연결된 회원, CONS-3)
  | "resume-sharing" // 다시 공유하기(공유를 그만둔 사람, CONS-3)
  | "reconsent-sharing" // 바뀐 공유 동의 문구로 다시 동의(옛 판으로 동의한 채 공유 중인 사람, 03 6-2, CONS-2c)

export const hasAction = <A extends string>(list: readonly A[], a: A) =>
  list.includes(a)
