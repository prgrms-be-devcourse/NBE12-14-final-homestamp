import { isConnected, notConnected } from "../../src/api/connected"
import { endpoints } from "../../src/api/endpoints"
import { ApiError } from "../../src/api/errors"
import { createHttpApi } from "../../src/api/http-api"
import type { HttpRequest } from "../../src/api/http-client"
import { PART_TEMPLATES } from "../../src/lib/room-parts"

// 화면 테스트용 서버 대역(#711). 화면은 늘 HTTP API를 쓰니, 테스트는 fetch 아래 요청 함수만 바꿔 끼워요.
// 처음 받는 목록(내 호실·알림·받은 초대·홈)은 빈 값으로 답하고, 나머지는 routes가 답하게 해요.
// 연결 목록(api/connected)에 없는 요청은 실제 클라이언트처럼 NOT_CONNECTED로 막아요.
type Method = "GET" | "POST"
export type Route = (
  method: Method,
  path: string,
  body: unknown,
) => unknown | Promise<unknown>

const EMPTY: Record<string, unknown> = {
  [endpoints.notifications]: [],
  [endpoints.invitations]: [],
  [endpoints.home]: { toAnswer: [], rooms: { items: [] } },
}

export interface FakeServer {
  request: HttpRequest
  calls: { method: Method; path: string; body: unknown }[]
}

// routes가 undefined를 돌려주면 기본 답(빈 목록·404)으로 넘어가요
export function fakeServer(routes: Route = () => undefined): FakeServer {
  const calls: FakeServer["calls"] = []
  const request = (async (
    method: Method,
    path: string,
    opts: { body?: unknown } = {},
  ) => {
    if (!isConnected(method, path)) throw notConnected()
    calls.push({ method, path, body: opts.body })
    const answer = await routes(method, path, opts.body)
    if (answer !== undefined) return answer
    const bare = path.split("?")[0]
    if (method === "GET" && bare === "/api/rooms")
      return { items: [], nextCursor: null }
    if (method === "GET" && bare in EMPTY) return EMPTY[bare]
    throw new ApiError({ status: 404, code: "NOT_FOUND", detail: "없어요." })
  }) as HttpRequest
  return { request, calls }
}

export const fakeApi = (routes?: Route) =>
  createHttpApi(fakeServer(routes).request)

// 테스트용 호실 하나: 302호, 내 쪽은 세입자, 상대(집주인)와 연결됨, 거주 중. 부위는 기본 목록 그대로예요
export const ROOM_302 = "302"
const region = {
  code: "1144012400",
  sido: "서울특별시",
  sigungu: "마포구",
  dong: "연남동",
}
const room302Summary = {
  id: ROOM_302,
  alias: "연남하우스 302호",
  region,
  status: "LIVING",
  mySide: "TENANT",
  counterpartStatus: "CONNECTED",
  joinedAway: false,
  nextStep: "NONE",
  createdAt: "2026-03-01T00:00:00Z",
}
const room302Detail = {
  ...room302Summary,
  moveInDate: "2026-03-01",
  createdBySide: "TENANT",
  myStatus: "CONNECTED",
  asOf: null,
  availableActions: ["repair-cases", "parts", "move-out"],
  counterpartMaskedPhone: null,
  endRequest: null,
  endedAt: null,
  endSoloReason: null,
}
// 302호 부위 목록(06 4-3 GET /api/rooms/{id}/parts). 부를 때마다 새로 만들어 테스트가 고쳐 써도 돼요
export const room302Parts = () => ({
  asOf: null as string | null,
  parts: PART_TEMPLATES.map((t, i) => ({
    id: `p${i}`,
    zone: t.zone,
    name: t.name,
    enabled: true,
    hidden: false,
    toggleable: t.optional,
  })),
})
export const room302: Route = (method, path) => {
  if (method !== "GET") return undefined
  const bare = path.split("?")[0]
  if (bare === "/api/rooms")
    return { items: [room302Summary], nextCursor: null }
  if (bare === endpoints.room(ROOM_302)) return room302Detail
  if (bare === endpoints.roomParts(ROOM_302)) return room302Parts()
  return undefined
}
// 302호 부위 서버(06 4-3 parts, ROOM-3). 목록을 들고 더하기·숨김·다시 보이기·켜고 끔에 서버처럼 답해요.
// 테스트는 state를 바꿔 "그사이 상대가 바꿈"·"정산 완료"를 만들고, actions로 한 행동을 봐요
export function partsServer() {
  const state = {
    list: room302Parts(),
    settled: false,
    actions: [] as string[],
  }
  const fail = (status: number, code: string, detail: string): never => {
    throw new ApiError({ status, code, detail })
  }
  const label = (p: { zone: string; name: string }) => `${p.zone} · ${p.name}`
  const route: Route = (method, path, body) => {
    const base = endpoints.roomParts(ROOM_302)
    if (method === "GET" && path === base) return structuredClone(state.list)
    if (method !== "POST" || !path.startsWith(base)) return undefined
    if (state.settled)
      fail(409, "SETTLED", "정산이 끝난 호실은 바꿀 수 없어요.")
    if (path === base) {
      const b = body as { zone: string; name: string }
      const part = {
        id: `added-${state.list.parts.length}`,
        zone: b.zone,
        name: b.name,
        enabled: true,
        hidden: false,
        toggleable: false,
      }
      state.list.parts.push(part)
      state.actions.push(`부위 추가 · ${label(part)}`)
      return structuredClone(part)
    }
    const [id, action] = path.slice(base.length + 1).split("/")
    const part = state.list.parts.find((p) => p.id === id)
    if (!part) return fail(404, "NOT_FOUND", "찾을 수 없는 부위예요.")
    if (action === "hide") {
      if (part.hidden) fail(409, "INVALID_STATE", "이미 숨긴 부위예요.")
      part.hidden = true
      state.actions.push(`부위 숨기기 · ${label(part)}`)
    } else if (action === "show") {
      if (!part.hidden) fail(409, "INVALID_STATE", "이미 보이는 부위예요.")
      part.hidden = false
      state.actions.push(`부위 다시 보이기 · ${label(part)}`)
    } else if (action === "toggle") {
      const { enabled } = body as { enabled: boolean }
      if (!part.toggleable)
        fail(400, "VALIDATION_FAILED", "설비·가전만 켜고 끌 수 있어요.")
      if (part.enabled === enabled)
        fail(409, "INVALID_STATE", "이미 그렇게 되어 있어요.")
      part.enabled = enabled
      state.actions.push(`${enabled ? "켜기" : "끄기"} · ${label(part)}`)
    }
    return structuredClone(part)
  }
  const find = (zone: string, name: string) =>
    state.list.parts.find((p) => p.zone === zone && p.name === name)!
  return { state, route, find }
}

// 여러 답을 차례로 물어요(앞의 것이 undefined면 다음으로)
export const routes =
  (...list: Route[]): Route =>
  async (m, p, b) => {
    for (const r of list) {
      const a = await r(m, p, b)
      if (a !== undefined) return a
    }
    return undefined
  }
