import { afterEach, describe, expect, it, vi } from "vitest"
import { fireEvent, render, screen, within } from "@testing-library/react"
import {
  createHttpAuth,
  createSession,
  type SharingRoom,
} from "../src/api/auth"
import { isConnected } from "../src/api/connected"
import { SharingSection } from "../src/features/member/sharing-section"
import {
  SHARING_EMPTY_MESSAGE,
  sharingAt,
  sharingHistoryLines,
  sharingStatusLine,
} from "../src/features/member/sharing-text"

// 설정 공유 내역(06 4-2 GET /api/me/sharing, S-18, CONS-2·3, #747)과 공유 그만두기·다시 공유 버튼(#314)

const room = (over: Partial<SharingRoom> = {}): SharingRoom => ({
  roomId: "r1",
  alias: "302호",
  region: {
    code: "1111010100",
    sido: "서울특별시",
    sigungu: "종로구",
    dong: "청운동",
  },
  roomStatus: "LIVING",
  mySide: "TENANT",
  myStatus: "CONNECTED",
  counterpartStatus: "CONNECTED",
  joinedAway: false,
  sharingStoppedAt: null,
  history: [
    { type: "SHARE_CONSENT", at: "2026-11-30T01:00:00Z", consentVersion: "v1" },
  ],
  ...over,
})

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  vi.unstubAllGlobals()
})

describe("공유 내역 API", () => {
  it("실제 서버로 보내는 연결 목록에 있다", () => {
    expect(isConnected("GET", "/api/me/sharing?size=100")).toBe(true)
  })

  it("nextCursor가 없을 때까지 최대 크기로 받아 이어 붙인다", async () => {
    const urls: string[] = []
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string, init: RequestInit) => {
        urls.push(`${init.method} ${url}`)
        if (url.endsWith("/api/auth/login")) return json({ accessToken: "A1" })
        if (url.endsWith("/api/me"))
          return json({
            id: "m1",
            email: "a@b.com",
            displayName: "정서윤",
            phone: "01012345678",
            smsEnabled: true,
            pendingAcknowledgements: [],
          })
        if (url === "/api/me/sharing?size=100")
          return json({ items: [room({ roomId: "r2" })], nextCursor: "r2" })
        if (url === "/api/me/sharing?size=100&cursor=r2")
          return json({ items: [room({ roomId: "r1" })], nextCursor: null })
        throw new Error(`예상하지 못한 요청: ${url}`)
      }),
    )
    const auth = createHttpAuth(createSession(""))
    await auth.login("a@b.com", "pw")
    urls.length = 0

    const rooms = await auth.sharingHistory()

    expect(rooms.map((r) => r.roomId)).toEqual(["r2", "r1"])
    expect(urls).toEqual([
      "GET /api/me/sharing?size=100",
      "GET /api/me/sharing?size=100&cursor=r2",
    ])
  })
})

describe("공유 내역 문구", () => {
  it("다시 공유하기의 RESUME_SHARING과 같은 시각 동의는 한 줄로 합친다", () => {
    const lines = sharingHistoryLines([
      {
        type: "SHARE_CONSENT",
        at: "2026-11-01T00:00:00Z",
        consentVersion: "v1",
      },
      {
        type: "STOP_SHARING",
        at: "2026-11-10T00:00:00Z",
        consentVersion: null,
      },
      {
        type: "RESUME_SHARING",
        at: "2026-11-20T00:00:00Z",
        consentVersion: null,
      },
      {
        type: "SHARE_CONSENT",
        at: "2026-11-20T00:00:00Z",
        consentVersion: "v2",
      },
    ])

    expect(lines.map((l) => l.text)).toEqual([
      "공유에 동의했어요 · 동의 문구 v1",
      "공유를 그만뒀어요",
      "다시 공유했어요 · 동의 문구 v2",
    ])
    expect(lines[2].at).toBe(sharingAt("2026-11-20T00:00:00Z"))
  })

  it("시각은 한국 시각으로 보인다", () => {
    expect(sharingAt("2026-11-30T15:30:00Z")).toContain("12월 1일")
  })

  it("내가 그만뒀으면 그 시각을, 상대가 그만뒀으면 상태만 보여 준다", () => {
    expect(
      sharingStatusLine(
        room({
          myStatus: "SHARING_STOPPED",
          sharingStoppedAt: "2026-11-30T01:00:00Z",
        }),
      ),
    ).toBe(`공유를 그만뒀어요 · ${sharingAt("2026-11-30T01:00:00Z")}`)
    expect(
      sharingStatusLine(room({ counterpartStatus: "SHARING_STOPPED" })),
    ).toBe("상대가 공유를 그만뒀어요")
    expect(sharingStatusLine(room({ joinedAway: true }))).toBe(
      "합치기 전 내 기록이에요. 읽기만 할 수 있어요",
    )
  })
})

describe("공유 내역 칸", () => {
  it("호실마다 상태와 이력을 보여 주고, 행동을 넘기지 않으면 버튼은 없다", async () => {
    render(<SharingSection load={async () => [room()]} />)

    const list = await screen.findByRole("list", { name: "호실별 공유 내역" })
    expect(within(list).getByText("청운동 302호 · 세입자 쪽")).toBeTruthy()
    expect(within(list).getByText("상대와 함께 보고 있어요")).toBeTruthy()
    expect(
      within(list).getByText(/공유에 동의했어요 · 동의 문구 v1/),
    ).toBeTruthy()
    // 행동(actions)을 넘기지 않으면(목업 등) 서버가 버튼을 줘도 그리지 않아요
    expect(screen.queryByRole("button")).toBeNull()
  })

  it("서버가 준 availableActions대로 버튼을 그리고, 그만두면 목록을 다시 받는다(#314)", async () => {
    const load = vi
      .fn<() => Promise<SharingRoom[]>>()
      .mockResolvedValueOnce([
        room({ availableActions: ["stop-sharing"] }),
        room({ roomId: "r2", alias: "401호", availableActions: [] }),
      ])
      .mockResolvedValueOnce([
        room({
          myStatus: "SHARING_STOPPED",
          availableActions: ["resume-sharing"],
        }),
      ])
    const stop = vi.fn(async () => true)
    render(
      <SharingSection
        load={load}
        actions={{ stop, resume: vi.fn(async () => true) }}
      />,
    )

    const stopButtons = await screen.findAllByRole("button", {
      name: "공유 그만두기",
    })
    expect(stopButtons).toHaveLength(1)
    expect(screen.queryByRole("button", { name: "다시 공유하기" })).toBeNull()

    fireEvent.click(stopButtons[0])
    const submits = screen.getAllByRole("button", { name: "공유 그만두기" })
    fireEvent.click(submits.at(-1)!)

    expect(
      await screen.findByRole("button", { name: "다시 공유하기" }),
    ).toBeTruthy()
    expect(stop).toHaveBeenCalledWith("r1")
    expect(load).toHaveBeenCalledTimes(2)
  })

  it("동의한 호실이 없으면 안내 한 줄이다", async () => {
    render(<SharingSection load={async () => []} />)

    expect(await screen.findByText(SHARING_EMPTY_MESSAGE)).toBeTruthy()
  })

  it("불러오지 못하면 알리고 다시 불러온다", async () => {
    const load = vi
      .fn<() => Promise<SharingRoom[]>>()
      .mockRejectedValueOnce(new Error("연결 오류"))
      .mockResolvedValueOnce([room()])
    render(<SharingSection load={load} />)

    expect(await screen.findByRole("alert")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "다시 불러오기" }))

    expect(
      await screen.findByRole("list", { name: "호실별 공유 내역" }),
    ).toBeTruthy()
    expect(load).toHaveBeenCalledTimes(2)
  })
})
