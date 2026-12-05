import type { Notice } from "@/data/demo"
import { seoulDate } from "./http-rooms"
import { RIGHTS_CONTACT } from "@/lib/rights-path"
import {
  isOtherSoloReason,
  soloReasonLabel,
  type ServerSoloReason,
} from "@/lib/solo-reason"

// 서비스 안 알림(06 4-1 GET /api/me/notifications, NOTI-7, #473). 서버는 문구를 저장하지 않아요(#116):
// 화면이 kind·topic·target으로 문구를 골라요(06 S-04 "답할 것"·"알려 드려요"·"서비스 안내").
// 서버가 이미 내 알림·만료 전 알림만 주므로(30일 뒤 만료) 여기서 거르지 않아요. 모르는 주제도 빼지 않고 일반 문구로 보여요.
export interface InAppNotificationBody {
  id: string
  kind: "RESPONSE" | "INFO" | "SERVICE" | string
  topic: string | null
  roomRecordId: string | null
  target: { kind: string; id: string } | null
  // 대상이 속한 상위 기록(진행 기록·지불이면 그 수리 건, 그 밖에는 null, #801). 홈 toAnswer의 parent와 같은 규칙이에요. 이전 서버는 보내지 않아요
  parent?: { kind: string; id: string } | null
  createdAt: string
  read: boolean
  // 하루 묶음 알림이면 그날 모인 수(NOTI-7b), 아니면 null. 이전 서버는 보내지 않아요
  count?: number | null
  // 거주 종료 시각(room_record.ended_at). 문장 날짜는 이 값으로, 없으면(이전 서버·지금 당사자가 아닌 호실) 알림 시각으로 써요
  endedAt?: string | null
  // 거주 종료 안내(RESIDENCE_ENDED)에만: 정산 자동 마감 예정 시각(지금 값, 정산 완료 뒤 null)과
  // 내가 요청했다가 거주 종료로 닫힌 확인 요청 수(#821). 다른 알림·이전 서버는 없어요
  autocloseDueAt?: string | null
  closedRequestCount?: number | null
  // 미확인 알림(REQUEST_UNCONFIRMED)에만: 미확인 때 서버가 정한 혼자 진행 이유(#868). 예전 알림·이전 서버는 없어요(주제 문구 그대로)
  soloReason?: ServerSoloReason | null
}

// 응답 필요 알림의 대상별 이름. 대상이 없거나 모르는 종류면 "기록"
const TARGET_NAME: Record<string, string> = {
  REPAIR_CASE: "수리 건",
  CAUSE_NOTE: "원인 설명",
  PROGRESS_NOTE: "진행 상황",
  PAYMENT: "지불 기록",
  // 입주·퇴거 점검이 같은 대상 종류라 "점검"이라고만 해요(F-14)
  INSPECTION: "점검",
  INSPECTION_ITEM: "점검 항목",
  SETTLEMENT: "정산",
  SETTLEMENT_TRANSFER: "송금 기록",
  CORRECTION_REQUEST: "고친 내용",
  ROOM_RECORD: "호실 기록",
}

const TOPIC_TITLE: Record<string, string> = {
  PHONE_VERIFICATION_RELEASED:
    "다른 계정이 이 번호를 인증해서 이 계정의 번호 인증이 풀렸어요",
  REPAIR_PHOTO_ADDED: "상대가 수리 건에 사진을 더했어요",
  // 상대가 자기가 올린 사진에 "잘못 올린 사진" 표시를 붙였어요(03 1-3 PHO-9, 08 "덧붙이기", #485). 응답이 필요 없는 안내예요
  PHOTO_MARKED_WRONG: "상대가 사진에 잘못 올린 사진 표시를 붙였어요",
  PHOTO_ERASE_REQUESTED: "다른 사람이 내가 올린 사진의 삭제를 요청했어요",
  PHOTO_ERASED_ON_REQUEST: "다른 사람의 요청으로 내가 올린 사진이 지워졌어요",
  // 같이 확인한 지불 합계가 바뀌어 합의가 풀렸거나 기다리던 안이 닫혔어요(03 E "(자동) 지불 합계 변경", 06 MONEY-3b, #549). 응답이 필요 없는 안내예요
  REPAIR_TOTAL_CHANGED: "전체 금액이 바뀌었어요",
  // 초대받은 사람이 문자 링크에서 그만 받기를 눌러 초대 번호가 비었어요(03 K, NOTI-8a, #531). 응답이 필요 없는 안내예요
  COUNTERPART_OPTED_OUT: "상대가 문자를 그만 받기로 했어요",
  REQUEST_UNCONFIRMED: "확인 요청에 72시간 동안 답이 오지 않았어요",
  PRIVACY_POLICY_CHANGED: "개인정보 처리 안내가 바뀌었어요",
  // 초대받은 사람이 연결했어요(03 1-4, 06 LINK-1g). 이름은 담지 않아요(#116)
  COUNTERPART_CONNECTED: "상대가 연결했어요 · 이제 함께 확인할 수 있어요",
  // 내 계정의 하루 문자 한도에 닿아 문자를 내일 아침으로 미뤘어요(06 NOTI-9b, #540). 하루 한 번, 계정 알림이에요
  SMS_DAILY_LIMIT_REACHED:
    "오늘 보낼 수 있는 문자를 다 써서 내일 아침에 보내요",
  // 함께 쓰던 상대가 탈퇴했어요(03 6-4, 06 KEEP-4b). 건수·이름은 담지 않아요(#370 Q11, #601 A 답). 남은 기록은 혼자 이어 갈 수 있어요
  COUNTERPART_WITHDRAWN: "상대가 탈퇴했어요",
  // 이 계정의 비밀번호가 바뀌었어요(03 L, 06 ACC-4a·5b, #606). 내가 하지 않은 변경을 알아채게 하는 계정 알림이에요
  PASSWORD_CHANGED: "비밀번호가 바뀌었어요",
  // 상대가 이 호실 기록 공유를 그만뒀어요(03 B·6-2 "상대 알림", CONS-3). 이름은 담지 않아요(#116)
  COUNTERPART_SHARING_STOPPED:
    "상대가 이 호실 기록 공유를 그만뒀어요 · 지금까지 함께 본 기록은 그대로 볼 수 있고, 지금부터 남기는 기록은 다시 공유되면 보여요",
  // 상대가 다시 공유했어요(03 B "다시 공유하기", 하루 묶음). 같은 날 여러 번이어도 같은 문구예요
  COUNTERPART_SHARING_RESUMED:
    "상대가 이 호실 기록을 다시 공유했어요 · 그만둔 동안의 기록도 보여요",
  // 상대 탈퇴 + 내가 그만둔 동안 상대가 남긴 기록이 이제 보여요(03 6-4, #370 Q11). 건수·이름은 담지 않아요
  COUNTERPART_WITHDRAWN_REVEALED:
    "상대가 탈퇴했어요 · 공유를 그만뒀던 동안 남긴 기록도 이제 보여요",
  // 정산 자동 마감 30일·7일 전 예고(06 KEEP-2b, 03 A, #537). 공유를 그만둔 사람도 받아요. 알림에 마감 날짜가 담기지 않아 날짜 없이 써요.
  // [다시 공유하기]는 알림 목록이 지금 서버 판단(공유 내역 availableActions)으로 붙여요(pages/notifications-page)
  AUTOCLOSE_SOON: "정산이 곧 지금 상태 그대로 마감돼요",
  // 상대의 답·상태 변경(03 K "알려 줌", 03 D·E "서비스 안 알림", #G1). 대상은 수리 건이라 누르면 수리 상세로 가고, 사유는 상세의 지금 사유에서 봐요.
  // 사유 글은 알림에 담지 않아요(#116)
  DEFECT_CONFIRMED: "상대가 하자에 맞아요로 답했어요",
  DEFECT_MORE_REQUESTED: "상대가 하자에 더 필요한 게 있다고 답했어요",
  DEFECT_DISPUTED: "상대가 하자가 사실과 다르다고 답했어요",
  REPAIR_STARTED: "상대가 수리를 시작했어요",
  REPAIR_NOT_DONE: "상대가 아직 안 됐다고 답했어요",
  REPAIR_CLOSE_CONFIRMED: "상대가 수리 종료를 확인했어요",
  CAUSE_NOTE_ANSWERED: "상대가 원인 설명에 답했어요",
  REPAIR_COST_DISPUTED: "상대가 수리비 나누기 안에 이견을 남겼어요",
}

// 거주 종료 안내(03 A 204, 08 부록 "거주 종료 안내", #821). 날짜는 호실의 거주 종료 시각(endedAt)을, 없을 때만 알림 시각을 한국 날짜로 써요.
// 닫힌 건수가 0이거나 없으면 그 문장을, 마감 예정일이 없으면(정산 완료 뒤) 마지막 문장을 빼요. 날짜를 계산하지 않아요
export function residenceEndedText(b: InAppNotificationBody): string {
  const closed = b.closedRequestCount ?? 0
  return [
    `${monthDay(b.endedAt ?? b.createdAt)} 거주 종료됐어요. 이제 정산을 마무리해요.`,
    closed > 0
      ? `기다리던 확인 요청 ${closed}건은 거주 종료로 닫혔어요(하자에 대한 의견은 정산이 끝나기 전까지 남길 수 있어요).`
      : undefined,
    "돈 문제는 정산 항목으로 올려 주세요.",
    b.autocloseDueAt
      ? `${monthDay(b.autocloseDueAt)}에는 지금 상태 그대로 마감돼요.`
      : undefined,
  ]
    .filter(Boolean)
    .join(" ")
}

export function noticeTitle(b: InAppNotificationBody): string {
  if (b.kind === "RESPONSE") {
    // 알림은 만료까지 남고 목록에 요청 상태가 없어요(03 K, 06 NOTI-7). 답했거나 닫힌 뒤에도 지금 할 일처럼 읽히지 않게
    // 일어난 일(요청이 왔어요)로 말해요. 지금 할 일은 홈 '확인할 일'과 상세 '내 차례'가 서버 기준으로 보여요
    const name = (b.target && TARGET_NAME[b.target.kind]) || "기록"
    return `${name} 확인 요청이 왔어요`
  }
  // 상대가 개인정보 때문에 사진을 지웠어요(03 6-1 PHO-5, 06 NOTI-7b). 같은 날 같은 호실이면 한 줄에 개수만 늘어요
  if (b.topic === "PHOTO_ERASED") {
    return b.count && b.count > 1
      ? `상대가 개인정보 때문에 사진 ${b.count}장을 지웠어요`
      : "상대가 개인정보 때문에 사진을 지웠어요"
  }
  if (b.topic === "RESIDENCE_ENDED") return residenceEndedText(b)
  // 연결 전 상대 등 시간이 지나서가 아닌 이유의 미확인은 "72시간 동안 답이 오지 않았어요"라고 하지 않아요(03 1-4 "답하지 않은 사람처럼 보이지 않게", #868)
  if (b.topic === "REQUEST_UNCONFIRMED" && isOtherSoloReason(b.soloReason)) {
    return `확인 요청 · 확인 없음 · ${soloReasonLabel(b.soloReason)}`
  }
  // 내가 공유를 그만둔 결과(03 B·6-2, CONS-3). 건수는 담지 않고 알림 시각(= 그만둔 날)을 기간으로 보여요(#116, #314 7308035785 1번)
  if (b.topic === "SHARING_STOPPED") return sharingStoppedTitle(b.createdAt)
  const known = b.topic ? TOPIC_TITLE[b.topic] : undefined
  if (known) return known
  return b.kind === "INFO" ? "새 소식이 있어요" : "서비스 안내가 있어요"
}

// "11월 20일"처럼 한국 날짜로
function monthDay(iso: string): string {
  const [, month, day] = seoulDate(iso).split("-")
  return `${Number(month)}월 ${Number(day)}일`
}

// 다른 의견의 갈 곳(03 926). 창구가 정해지기 전에는 없는 창구를 가리키지 않고 공개 안내(/rights)를 보라고만 해요.
// 정해진 뒤에도 알림에는 기한을 적지 않아요: 10일은 삭제·처리정지 요구의 결과 통지에만 해당해(03 969) 안내 화면의 접수 줄이 말해요
export function sharingStoppedTitle(
  createdAt: string,
  contact: string | null = RIGHTS_CONTACT,
): string {
  const objection = contact
    ? "다른 의견은 설정(내 계정)의 개인정보·권리 요청 안내에 있는 창구로 보내 주세요"
    : "다른 의견이 있으면 설정(내 계정)의 개인정보·권리 요청 안내를 봐 주세요"
  return `이 호실 기록 공유를 그만뒀어요 · ${monthDay(createdAt)}까지 함께 본 기록은 보관 기간까지 상대에게 남아요 · ${objection}`
}

export function toNotice(b: InAppNotificationBody): Notice {
  const target = b.target ?? undefined
  return {
    id: b.id,
    // 계정 알림(번호 인증 해제 등)은 호실이 없어요
    roomId: b.roomRecordId ?? "",
    title: noticeTitle(b),
    read: b.read,
    kind: b.kind === "RESPONSE" || b.kind === "INFO" ? b.kind : "SERVICE",
    topic: b.topic ?? undefined,
    createdAt: b.createdAt,
    target,
    // 누르면 열 수리 상세: 대상이 수리 건이면 그 건, 진행 기록·지불이면 상위 수리 건(홈과 같은 곳, #801). 답은 그 상세에서 대상으로 해요
    repairId:
      target?.kind === "REPAIR_CASE"
        ? target.id
        : b.parent?.kind === "REPAIR_CASE"
          ? b.parent.id
          : undefined,
  }
}

export function toNotices(body: unknown): Notice[] {
  if (!Array.isArray(body)) return []
  return (body as InAppNotificationBody[]).map(toNotice)
}
