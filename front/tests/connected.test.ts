import { afterEach, describe, expect, it, vi } from "vitest"
import { createHttpClient } from "../src/api/http-client"
import { CONNECTED_APIS, isConnected } from "../src/api/connected"
import { createHttpApi } from "../src/api/http-api"
import type { Session } from "../src/api/types"

afterEach(() => vi.unstubAllGlobals())

describe("HTTP 모드는 연결을 마친 API만 서버로 보내요", () => {
  it("로그인·재발급·로그아웃·내 정보·홈과 가입·휴대폰 인증을 연결했어요(내 정보 아래 다른 주소는 아직)", () => {
    expect(CONNECTED_APIS.length).toBeGreaterThan(0)
    expect(isConnected("POST", "/api/auth/login")).toBe(true)
    expect(isConnected("POST", "/api/auth/refresh")).toBe(true)
    expect(isConnected("POST", "/api/auth/logout")).toBe(true)
    expect(isConnected("GET", "/api/me")).toBe(true)
    expect(isConnected("GET", "/api/me/home")).toBe(true)
    expect(isConnected("POST", "/api/auth/signup")).toBe(true)
    expect(isConnected("POST", "/api/auth/phone-verifications")).toBe(true)
    expect(
      isConnected("POST", "/api/auth/phone-verifications/abc-123/verify"),
    ).toBe(true)
    expect(
      isConnected("POST", "/api/auth/phone-verifications/a/b/verify"),
    ).toBe(false)
  })
  it("연결 전 API는 서버로 보내지 않고 NOT_CONNECTED로 알려요", async () => {
    const fetch = vi.fn()
    vi.stubGlobal("fetch", fetch)
    const request = createHttpClient({ baseUrl: "" })
    await expect(
      request("GET", "/api/me/notifications/unread-count"),
    ).rejects.toMatchObject({
      code: "NOT_CONNECTED",
    })
    expect(fetch).not.toHaveBeenCalled()
  })
  it("연결을 마친 API는 서버로 보내고, Retry-After를 오류에 담아요", async () => {
    const fetch = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: "RATE_LIMITED", detail: "잠시만" }), {
        status: 429,
        headers: { "Retry-After": "42" },
      }),
    )
    vi.stubGlobal("fetch", fetch)
    const request = createHttpClient({ baseUrl: "", allow: () => true })
    await expect(
      request("POST", "/api/auth/phone-verifications", { body: {} }),
    ).rejects.toMatchObject({ code: "RATE_LIMITED", retryAfter: 42 })
    expect(fetch).toHaveBeenCalledTimes(1)
  })
  it("본 요청 열람 적기(06 4-1 POST /api/rooms/{id}/requests/shown)는 POST만 서버로 보내요(#678)", () => {
    const room = "11111111-1111-4111-8111-111111111111"
    expect(isConnected("POST", `/api/rooms/${room}/requests/shown`)).toBe(true)
    expect(isConnected("GET", `/api/rooms/${room}/requests/shown`)).toBe(false)
  })

  it("회원 문자 링크 열기(06 4-1 POST /api/me/notices/{id}/open)는 POST만 서버로 보내요", () => {
    const id = "0193f5a2-7c1e-7b3a-9d2f-1a2b3c4d5e6f"
    expect(isConnected("POST", `/api/me/notices/${id}/open`)).toBe(true)
    expect(isConnected("GET", `/api/me/notices/${id}/open`)).toBe(false)
    expect(isConnected("POST", `/api/me/notices/${id}`)).toBe(false)
    expect(isConnected("POST", `/api/me/notices/a/b/open`)).toBe(false)
  })
  it("회원 문자 링크 열기는 기본 HTTP 클라이언트로 서버에 닿고 응답을 그대로 돌려줘요(#533)", async () => {
    const id = "0193f5a2-7c1e-7b3a-9d2f-1a2b3c4d5e6f"
    const opened = {
      roomRecordId: "0193f5a2-0000-7000-8000-000000000001",
      target: {
        kind: "REPAIR_CASE",
        id: "0193f5a2-0000-7000-8000-000000000002",
      },
    }
    const fetch = vi.fn().mockResolvedValue(
      new Response(JSON.stringify(opened), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }),
    )
    vi.stubGlobal("fetch", fetch)
    // allow를 넘기지 않아 실제 연결 목록(CONNECTED_APIS)으로 거릅니다
    const api = createHttpApi(createHttpClient({ baseUrl: "" }))
    await expect(
      api.openMemberNotice({ accountId: "me" } as Session, id),
    ).resolves.toEqual(opened)
    expect(fetch).toHaveBeenCalledTimes(1)
    const [url, init] = fetch.mock.calls[0] as [string, RequestInit]
    expect(url).toBe(`/api/me/notices/${id}/open`)
    expect(init.method).toBe("POST")
    // 다시 불러도 같은 답이라 멱등 키를 보내지 않아요(06 4-1)
    expect(init.headers).not.toHaveProperty("Idempotency-Key")
  })
  it("법정동 찾기·단계 선택(06 4-3)은 GET만 서버로 보내요", () => {
    expect(isConnected("GET", "/api/regions/search?q=%EC%B2%AD%EC%9A%B4")).toBe(
      true,
    )
    expect(isConnected("GET", "/api/regions")).toBe(true)
    expect(isConnected("GET", "/api/regions?parent=11")).toBe(true)
    expect(isConnected("POST", "/api/regions")).toBe(false)
    expect(isConnected("GET", "/api/regions/11")).toBe(false)
  })
  it("상대 초대·번호 고쳐 다시 초대를 보내요(#430)", () => {
    expect(isConnected("POST", "/api/rooms/r1/invite")).toBe(true)
    expect(isConnected("POST", "/api/rooms/r1/counterpart-phone")).toBe(true)
    expect(isConnected("POST", "/api/rooms/r1/invite/x")).toBe(false)
  })
  it("수리 건 지불 기록·부담 제안·금액 응답·지불 보충(06 4-6)을 보내요", () => {
    expect(isConnected("POST", "/api/repair-cases/c1/payments")).toBe(true)
    expect(isConnected("POST", "/api/repair-cases/c1/proposals")).toBe(true)
    expect(isConnected("POST", "/api/payments/p1/respond")).toBe(true)
    expect(isConnected("POST", "/api/payments/p1/supplement")).toBe(true)
    expect(isConnected("POST", "/api/repair-cases/c1/counter")).toBe(false)
  })
})
