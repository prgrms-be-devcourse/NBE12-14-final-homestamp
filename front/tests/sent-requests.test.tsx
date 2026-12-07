import { afterEach, describe, expect, test, vi } from "vitest"
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react"
import { ApiProvider } from "../src/api"
import { createHttpApi } from "../src/api/http-api"
import { createHttpClient } from "../src/api/http-client"
import { isConnected } from "../src/api/connected"
import type { SentRequestBody, SentRequestStep } from "../src/api/sent-requests"
import {
  failedGuide,
  historyRows,
  lineText,
  remainingText,
  sentFor,
} from "../src/lib/sent-requests"
import {
  SentLine,
  SentRequestsProvider,
} from "../src/components/common/sent-line"

// 보낸 쪽 통지 상태 한 줄과 [다시 보내기](06 4-9, NOTI-4a·4b·6b, #536). 서버 응답 모양은 SentRequestView 그대로예요
afterEach(() => vi.unstubAllGlobals())

const step = (patch: Partial<SentRequestStep> = {}): SentRequestStep => ({
  kind: "REQUEST",
  channel: "SMS",
  status: "DELIVERED",
  requestedAt: "2026-12-01T01:00:00Z",
  sentAt: "2026-12-01T01:01:00Z",
  deliveredAt: "2026-12-01T01:02:00Z",
  viewedAt: null,
  failedAt: null,
  cancelledAt: null,
  ...patch,
})
const sent = (patch: Partial<SentRequestBody> = {}): SentRequestBody => ({
  requestId: "req-1",
  kind: "DEFECT_CONFIRM",
  target: { kind: "REPAIR_CASE", id: "case-1" },
  status: "WAITING",
  line: "DELIVERED",
  renotified: false,
  remainingUntil: null,
  remainingEstimated: false,
  resend: null,
  history: [step()],
  ...patch,
})
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
const problem = (code: string) =>
  new Response(JSON.stringify({ status: 409, code, detail: code }), {
    status: 409,
    headers: { "Content-Type": "application/problem+json" },
  })

describe("연결 목록과 client", () => {
  test("목록 조회와 다시 보내기만 서버로 보내요", () => {
    expect(isConnected("GET", "/api/rooms/r1/sent-requests")).toBe(true)
    expect(isConnected("POST", "/api/notices/n1/resend")).toBe(true)
    expect(isConnected("POST", "/api/rooms/r1/sent-requests")).toBe(false)
  })

  test("다시 보내기는 POST에 넘겨준 멱등 키를 붙여요", async () => {
    const fetch = vi.fn(async () => json({ noticeId: "n2" }))
    vi.stubGlobal("fetch", fetch)
    const api = createHttpApi(createHttpClient({ baseUrl: "" }))
    await expect(api.sentRequests!.resend("n1", "key-1")).resolves.toEqual({
      noticeId: "n2",
    })
    const [url, init] = fetch.mock.calls[0] as unknown as [string, RequestInit]
    expect(url).toBe("/api/notices/n1/resend")
    expect(init.method).toBe("POST")
    expect((init.headers as Record<string, string>)["Idempotency-Key"]).toBe(
      "key-1",
    )
  })
})

describe("줄의 말과 고르기", () => {
  test("06 NOTI-4a 문구를 그대로 쓰고, 재통지면 앞에 '다시 알렸어요'를 붙여요", () => {
    expect(lineText({ line: "SOON", renotified: false })).toBe("곧 보낼게요")
    expect(lineText({ line: "LATER", renotified: false })).toBe(
      "아침에 보낼게요",
    )
    expect(lineText({ line: "SENT", renotified: false })).toBe(
      "보냈어요 · 받았는지 확인 중",
    )
    expect(lineText({ line: "FAILED", renotified: false })).toBe(
      "문자 전달을 확인하지 못했어요",
    )
    expect(lineText({ line: "IN_APP", renotified: false })).toBe(
      "서비스 안 알림으로 알렸어요",
    )
    expect(lineText({ line: "VIEWED", renotified: true })).toBe(
      "다시 알렸어요 · 열어 봤어요",
    )
  })

  test("보냈지만 받기 전에는 남은 시간 대신 72시간을 언제부터 세는지만 보여요(NOTI-4b)", () => {
    const now = new Date("2026-12-01T00:00:00Z")
    expect(
      remainingText(
        sent({ line: "SENT", remainingUntil: "2026-12-02T00:00:00Z" }),
        now,
      ),
    ).toBe("받으면 그때부터 72시간을 세요")
    expect(remainingText(sent({ line: "LATER" }), now)).toBeUndefined()
    expect(
      remainingText(sent({ remainingUntil: "2026-12-01T05:00:00Z" }), now),
    ).toBe("5시간 남음")
    expect(
      remainingText(
        sent({
          remainingUntil: "2026-12-01T05:00:00Z",
          remainingEstimated: true,
        }),
        now,
      ),
    ).toBe("약 5시간 남음")
    // 미확인이 된 요청과 지난 기한은 남은 시간이 없어요
    expect(
      remainingText(
        sent({ status: "UNCONFIRMED", remainingUntil: "2026-12-01T05:00:00Z" }),
        now,
      ),
    ).toBeUndefined()
    expect(
      remainingText(sent({ remainingUntil: "2026-11-30T05:00:00Z" }), now),
    ).toBeUndefined()
  })

  test("같은 기록이면 열린 요청 중 가장 최근 것, 닫힌 요청·통지 없는 요청은 줄이 없어요", () => {
    const target = { kind: "REPAIR_CASE", id: "case-1" }
    const list = [
      sent({ requestId: "old", status: "UNCONFIRMED" }),
      sent({ requestId: "new", line: "SOON" }),
      sent({ requestId: "closed", status: "CLOSED", line: "SOON" }),
    ]
    expect(sentFor(list, "DEFECT_CONFIRM", target)?.requestId).toBe("new")
    expect(sentFor(list, "CLOSE_CONFIRM", target)).toBeUndefined()
    expect(
      sentFor([sent({ line: null })], "DEFECT_CONFIRM", target),
    ).toBeUndefined()
    expect(
      sentFor([sent({ status: "ANSWERED" })], "DEFECT_CONFIRM", target),
    ).toBeUndefined()
  })

  test("이력은 보내기 전 취소된 통지를 건너뛰고, 없는 시각은 비워요", () => {
    const rows = historyRows([
      step({ status: "CANCELLED", cancelledAt: "2026-12-01T00:30:00Z" }),
      step({
        kind: "RENOTIFY",
        channel: "IN_APP",
        sentAt: null,
        deliveredAt: null,
      }),
    ])
    expect(rows).toHaveLength(1)
    expect(rows[0].title).toBe("서비스 안 알림 · 다시 알림")
    expect(rows[0].times.map((t) => t.label)).toEqual(["보낼 준비"])
  })
})

// 화면: 서버 대역(fetch)으로 목록 → 줄 → 다시 보내기
function renderLine(
  fetch: (url: string, init?: RequestInit) => Promise<Response>,
) {
  vi.stubGlobal("fetch", vi.fn(fetch))
  const api = createHttpApi(createHttpClient({ baseUrl: "" }))
  render(
    <ApiProvider api={api} accountId="m1">
      <SentRequestsProvider roomId="room-1" enabled>
        <SentLine
          kind="DEFECT_CONFIRM"
          target={{ kind: "REPAIR_CASE", id: "case-1" }}
        />
      </SentRequestsProvider>
    </ApiProvider>,
  )
}
const failed = sent({
  line: "FAILED",
  resend: "n1",
  history: [step({ status: "FAILED", failedAt: "2026-12-01T02:00:00Z" })],
})

describe("상태 한 줄 화면", () => {
  test("줄을 누르면 알림 이력을 펼쳐요. '발송 성공'이라는 말은 없어요", async () => {
    renderLine(async () => json([sent()]))
    const line = await screen.findByRole("button", { name: /받았어요/ })
    expect(screen.queryByRole("button", { name: "다시 보내기" })).toBeNull()
    fireEvent.click(line)
    const history = screen.getByRole("list", { name: "알림 이력" })
    expect(within(history).getByText("문자 · 확인 요청")).toBeTruthy()
    expect(document.body.textContent).not.toContain("발송 성공")
  })

  test("받는 쪽(빈 목록)이나 닫힌 요청이면 줄이 없어요", async () => {
    const fetch = vi.fn(async () => json([sent({ status: "CLOSED" })]))
    renderLine(fetch)
    await waitFor(() => expect(fetch).toHaveBeenCalled())
    expect(screen.queryByRole("button", { name: /알림 이력/ })).toBeNull()
  })

  test("[다시 보내기]가 200이면 '곧 보낼게요'로 두고 목록을 다시 읽어요", async () => {
    let listed = 0
    const calls: string[] = []
    renderLine(async (url, init) => {
      calls.push(`${init?.method ?? "GET"} ${url}`)
      if (init?.method === "POST") return json({ noticeId: "n2" })
      listed += 1
      // 다시 읽은 목록: 새 통지가 줄을 정하고 resend는 없어요
      return json([
        listed === 1
          ? failed
          : sent({ line: "SOON", history: [...failed.history, step()] }),
      ])
    })
    fireEvent.click(await screen.findByRole("button", { name: "다시 보내기" }))
    await screen.findByRole("button", { name: /곧 보낼게요/ })
    await waitFor(() => expect(listed).toBe(2))
    expect(screen.queryByRole("button", { name: "다시 보내기" })).toBeNull()
    expect(document.body.textContent).not.toContain("다시 보냈어요")
    expect(calls).toContain("POST /api/notices/n1/resend")
  })

  test("RESEND_USED면 06 4-10 문구를 보이고 다시 읽어 버튼을 없애요", async () => {
    let listed = 0
    renderLine(async (_url, init) => {
      if (init?.method === "POST") return problem("RESEND_USED")
      listed += 1
      return json([failed])
    })
    fireEvent.click(await screen.findByRole("button", { name: "다시 보내기" }))
    await screen.findByText("이 문자는 더 다시 보낼 수 없어요")
    await waitFor(() => expect(listed).toBe(2))
    expect(screen.queryByRole("button", { name: "다시 보내기" })).toBeNull()
  })

  test("INVALID_STATE도 다시 읽고 버튼을 없애요", async () => {
    let listed = 0
    renderLine(async (_url, init) => {
      if (init?.method === "POST") return problem("INVALID_STATE")
      listed += 1
      return json([listed === 1 ? failed : { ...failed, resend: null }])
    })
    fireEvent.click(await screen.findByRole("button", { name: "다시 보내기" }))
    await screen.findByText("이미 상태가 바뀌었어요. 다시 불러올게요")
    await waitFor(() => expect(listed).toBe(2))
    expect(screen.queryByRole("button", { name: "다시 보내기" })).toBeNull()
  })

  test("연결이 끊겨 다시 누르면 같은 멱등 키로 보내요", async () => {
    const keys: string[] = []
    let posts = 0
    renderLine(async (_url, init) => {
      if (init?.method !== "POST") return json([failed])
      keys.push((init.headers as Record<string, string>)["Idempotency-Key"])
      posts += 1
      if (posts === 1) throw new TypeError("network")
      return json({ noticeId: "n2" })
    })
    fireEvent.click(await screen.findByRole("button", { name: "다시 보내기" }))
    fireEvent.click(await screen.findByRole("button", { name: "다시 보내기" }))
    await waitFor(() => expect(keys).toHaveLength(2))
    expect(keys[0]).toBe(keys[1])
  })
})

// UX-14: 보내는 중인 줄은 새 폴링 없이 [상태 새로 보기]로 기존 목록을 다시 읽어요
describe("보내는 중 줄 다시 읽기", () => {
  test("'곧 보낼게요'에서 누르면 목록을 다시 읽어 '받았어요'로 바뀐다", async () => {
    let listed = 0
    renderLine(async () => {
      listed += 1
      return json([listed === 1 ? sent({ line: "SOON" }) : sent()])
    })
    await screen.findByRole("button", { name: /곧 보낼게요/ })
    fireEvent.click(screen.getByRole("button", { name: "상태 새로 보기" }))
    await screen.findByRole("button", { name: /받았어요/ })
    expect(listed).toBe(2)
    expect(screen.queryByRole("button", { name: "상태 새로 보기" })).toBeNull()
  })
  test("받았어요·문자 전달을 확인하지 못했어요 줄에는 버튼이 없다", async () => {
    renderLine(async () => json([failed]))
    await screen.findByRole("button", { name: /문자 전달을 확인하지 못했어요/ })
    expect(screen.queryByRole("button", { name: "상태 새로 보기" })).toBeNull()
  })
})

// v0.5 문자 실패 원인 안내(06 4-9 history[].failureCause, decisions 2026-12-07). 버튼 조건은 서버 resend 그대로예요
describe("문자 실패 원인 안내", () => {
  const failedStep = (failureCause: SentRequestStep["failureCause"]) =>
    step({
      status: "FAILED",
      deliveredAt: null,
      failedAt: "2026-12-01T02:00:00Z",
      failureCause,
    })
  const UNKNOWN =
    "상대에게 전달됐는지 확인하지 못했어요. 받지 않았다는 뜻은 아니에요."
  const DUPLICATE =
    "앞 문자가 늦게 도착했다면 상대가 같은 문자를 두 번 받을 수 있어요."
  const NO_RESEND = "지금은 다시 보낼 수 없어요."
  const STAYS =
    "이 실패만으로는 혼자 진행이 열리지 않고, 요청은 그대로 기다려요."
  const IN_APP =
    "상대가 서비스 안 알림을 열면 '열어 봤어요'로 바뀌고 그때부터 답을 기다려요."

  test("원인이 없으면(결과 모름 포함) 전달을 확인하지 못했다고만 하고, 다시 보낼 수 있으면 두 번 받을 수 있다고 알려요", () => {
    expect(
      failedGuide(
        sent({ line: "FAILED", resend: "n1", history: [failedStep(null)] }),
      ),
    ).toEqual([UNKNOWN, DUPLICATE])
    // 이전 서버 응답(칸 없음)도 원인 없음으로 읽어요
    const { failureCause: _omit, ...old } = failedStep(null)
    void _omit
    expect(
      failedGuide(sent({ line: "FAILED", resend: null, history: [old] })),
    ).toEqual([UNKNOWN, NO_RESEND])
  })

  test("우리 쪽 원인은 상대 탓이 아니라고 하고, 확인되지 않았으면 '보여요'로 말해요. 중복 안내는 없어요", () => {
    expect(
      failedGuide(
        sent({
          line: "FAILED",
          resend: "n1",
          history: [failedStep("OPERATIONAL")],
        }),
      ),
    ).toEqual([
      "문자 서비스 쪽 문제로 보내지 못했어요. 상대 쪽 문제가 아니에요.",
      STAYS,
    ])
    expect(
      failedGuide(
        sent({
          line: "FAILED",
          resend: null,
          history: [failedStep("OPERATIONAL_SUSPECTED")],
        }),
      ),
    ).toEqual([
      "문자 서비스 쪽 문제로 보내지 못한 것으로 보여요. 원인은 확인되지 않았어요.",
      NO_RESEND,
      STAYS,
    ])
  })

  test("원인은 마지막 문자 통지 기준이고, 서비스 안 알림을 받는 상대면 알림을 열 때 이어진다고 알려요", () => {
    const history = [
      failedStep("OPERATIONAL"),
      step({
        channel: "IN_APP",
        status: "REQUESTED",
        sentAt: null,
        deliveredAt: null,
      }),
      { ...failedStep(null), requestedAt: "2026-12-02T01:00:00Z" },
      // 보내기 전 취소한 통지는 줄도 원인도 정하지 않아요
      step({
        status: "CANCELLED",
        sentAt: null,
        deliveredAt: null,
        cancelledAt: "2026-12-03T01:00:00Z",
      }),
    ]
    expect(
      failedGuide(
        sent({ line: "FAILED", status: "UNCONFIRMED", resend: null, history }),
      ),
    ).toEqual([UNKNOWN, NO_RESEND, IN_APP])
  })

  test("실패가 아닌 줄에는 안내가 없어요", () => {
    expect(failedGuide(sent())).toEqual([])
    expect(failedGuide(sent({ line: "SENT" }))).toEqual([])
  })

  test("알림 이력의 실패 시각은 원인에 따라 '보내지 못함'·'전달 확인 못 함'으로 적어요", () => {
    const rows = historyRows([
      failedStep("OPERATIONAL_SUSPECTED"),
      failedStep(null),
    ])
    expect(rows.map((r) => r.times.map((t) => t.label))).toEqual([
      ["보낼 준비", "보냄", "보내지 못함"],
      ["보낼 준비", "보냄", "전달 확인 못 함"],
    ])
  })

  test("화면: 줄 아래에 안내가 보이고 [다시 보내기] 조건은 서버 resend 그대로예요", async () => {
    renderLine(async () =>
      json([
        sent({
          line: "FAILED",
          resend: null,
          history: [failedStep("OPERATIONAL")],
        }),
      ]),
    )
    await screen.findByRole("button", { name: /문자 전달을 확인하지 못했어요/ })
    expect(
      screen.getByText(
        "문자 서비스 쪽 문제로 보내지 못했어요. 상대 쪽 문제가 아니에요.",
      ),
    ).toBeTruthy()
    expect(screen.getByText(NO_RESEND)).toBeTruthy()
    expect(screen.queryByRole("button", { name: "다시 보내기" })).toBeNull()
  })
})
