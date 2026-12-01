import { toPath } from "@/lib/router"

// 회원 문자 링크(06 NOTI-3c·NOTI-8b, 4-1 `POST /api/me/notices/{id}/open`, #533·#548).
// 연결된 회원에게 가는 응답 요청 문자에만 `/r/<통지 ID>`가 붙어요(토큰 없음, 로그인해야 열림).

export interface RequestTarget {
  kind: string
  id: string
}

// 모은 문자(NOTI-1)에 담긴 열린 요청 하나
export interface BatchItem {
  requestId: string
  target: RequestTarget
}

// 06 4-1 open 응답. 화면은 이 값으로만 상세 주소를 만들어요(돌아올 주소에서 상세 경로를 받지 않음)
// batch: 모은 문자를 이끈 통지면 그 문자에 담긴 내 열린 요청, 혼자 나간 문자면 null(#678 A 7298780547)
export interface NoticeOpened {
  roomRecordId: string
  target: RequestTarget
  batch?: BatchItem[] | null
}

// open 뒤 갈 곳. batch가 없을 때만 target을 써요
// - single: 혼자 나간 문자 → target 상세(그리기 전 열람은 open이 이미 적음)
// - one: 모은 문자에 남은 열린 요청이 하나 → 그 요청 상세(가기 전에 shown으로 그 한 건만 열람)
// - list: 둘 이상 → "확인할 것 N건" 목록(그린 뒤 shown)
// - done: 모두 닫힘 → 호실의 확인 카드로("이 문자의 확인은 모두 끝났어요", shown 없음)
export type OpenedRoute =
  | { kind: "single"; path: string }
  | { kind: "one"; path: string; item: BatchItem }
  | { kind: "list"; items: BatchItem[] }
  | { kind: "done"; path: string }

export function routeOfOpened(opened: NoticeOpened): OpenedRoute {
  const { roomRecordId, batch } = opened
  if (!batch) return { kind: "single", path: pathOfOpened(opened) }
  if (batch.length === 0)
    return {
      kind: "done",
      path: pathOfOpened({
        roomRecordId,
        target: { kind: "ROOM_RECORD", id: roomRecordId },
      }),
    }
  if (batch.length === 1) {
    const [item] = batch
    return {
      kind: "one",
      item,
      path: pathOfOpened({ roomRecordId, target: item.target }),
    }
  }
  return { kind: "list", items: batch }
}

export const MEMBER_LINK_PREFIX = "/r/"

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

// `/r/{UUID}` 모양일 때만 통지 ID를 돌려줘요(끝의 `/` 하나는 받아요). 다른 경로·다른 값은 회원 문자 링크가 아니에요.
// 로그인 뒤 돌아올 주소도 이 모양만 받아서, 다른 사이트나 다른 경로로 보내는 값은 쓰지 않아요(열린 이동 막기, #533)
export function memberNoticeIdOf(
  pathname = window.location.pathname,
): string | undefined {
  if (!pathname.startsWith(MEMBER_LINK_PREFIX)) return undefined
  const rest = pathname.slice(MEMBER_LINK_PREFIX.length).replace(/\/$/, "")
  return UUID.test(rest) ? rest.toLowerCase() : undefined
}

// 응답 요청 대상에 맞는 호실 안 화면 주소. 고르는 기준은 답할 것 카드(lib/answer-cards `recordRoute`)와 같아요:
// 수리 건은 상세, 점검·점검 항목은 점검, 정산·정산 항목·송금은 정산, 호실 기록 자체(거주 종료·정산 끝내기)는 호실 요약,
// 그 밖(원인 메모·진행 상황·지불·고친 내용 등, 상위 기록 ID가 응답에 없음)은 호실 경과에서 찾아요.
// recordRoute는 송금을 받은 돈 확인일 때만 정산으로 보내지만, open 응답에는 요청 종류가 없어 송금은 늘 정산 화면으로 보내요
// (송금 고친 내용 확인도 정산 화면의 그 송금에서 찾을 수 있음)
export function pathOfOpened({
  roomRecordId,
  target,
}: Pick<NoticeOpened, "roomRecordId" | "target">): string {
  const roomId = roomRecordId
  const base = { roomId, repairId: "" }
  switch (target.kind) {
    case "REPAIR_CASE":
      return toPath({ ...base, page: "detail", repairId: target.id })
    case "INSPECTION":
    case "INSPECTION_ITEM":
      return toPath({ ...base, page: "inspection" })
    case "SETTLEMENT":
    case "SETTLEMENT_ITEM":
    case "SETTLEMENT_TRANSFER":
      return toPath({ ...base, page: "checkout" })
    case "ROOM_RECORD":
      return toPath({ ...base, page: "home" })
    default:
      return toPath({ ...base, page: "timeline" })
  }
}
