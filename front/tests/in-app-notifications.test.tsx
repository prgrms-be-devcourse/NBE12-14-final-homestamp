import { afterEach, describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
import { createHttpApi } from "../src/api/http-api"
import { createHttpClient, type HttpRequest } from "../src/api/http-client"
import { createHttpRecords } from "../src/api/http-records"
import { ApiError } from "../src/api/errors"
import { endpoints } from "../src/api/endpoints"
import { isConnected } from "../src/api/connected"
import {
  sharingStoppedTitle,
  toNotices,
  type InAppNotificationBody,
} from "../src/api/http-notifications"
import { ConfirmCard } from "../src/components/common/confirm-card"
import type { Notice } from "../src/data/demo"

// 서비스 안 알림을 서버 API(06 4-1, NOTI-7, #473)에 연결(#507). 읽음은 응답·동의가 아니고, 목록을 받거나 보여 주는 것은 읽음이 아니에요.
afterEach(() => vi.unstubAllGlobals())

const body = (
  patch: Partial<InAppNotificationBody> = {},
): InAppNotificationBody => ({
  id: "n1",
  kind: "RESPONSE",
  topic: null,
  roomRecordId: "room-1",
  target: { kind: "REPAIR_CASE", id: "case-1" },
  createdAt: "2026-11-29T01:00:00Z",
  read: false,
  ...patch,
})

describe("서버 알림 → 화면 알림", () => {
  test("응답 필요 알림은 대상 이름으로 문구를 고르고 수리 건이면 그 상세로 간다", () => {
    const [n] = toNotices([body()])
    expect(n).toMatchObject({
      id: "n1",
      roomId: "room-1",
      title: "수리 건 확인 요청이 왔어요",
      read: false,
      kind: "RESPONSE",
      repairId: "case-1",
      createdAt: "2026-11-29T01:00:00Z",
    })
    expect(n.to).toBeUndefined()
  })
  test("진행 기록·지불 대상이면 상위 수리 건 상세로 간다(홈과 같은 곳, #801)", () => {
    for (const kind of ["PROGRESS_NOTE", "PAYMENT"]) {
      const [n] = toNotices([
        body({
          target: { kind, id: "target-1" },
          parent: { kind: "REPAIR_CASE", id: "case-9" },
        }),
      ])
      expect(n.repairId).toBe("case-9")
      // 답할 대상은 그대로 둬요(상세에서 대상으로 답함)
      expect(n.target).toEqual({ kind, id: "target-1" })
    }
  })
  test("상위 기록이 없거나(지워짐·공유 중단·이전 서버) 수리 건이 아니면 지금처럼 경과로 간다", () => {
    for (const parent of [null, undefined, { kind: "SETTLEMENT", id: "s-1" }]) {
      const [n] = toNotices([
        body({ target: { kind: "PROGRESS_NOTE", id: "note-1" }, parent }),
      ])
      expect(n.repairId).toBeUndefined()
    }
  })
  test("대상이 수리 건이면 그 건으로 간다", () => {
    const [n] = toNotices([
      body({ parent: { kind: "REPAIR_CASE", id: "other-case" } }),
    ])
    expect(n.repairId).toBe("case-1")
  })
  test("계정 알림은 호실이 없고, 아는 주제는 그 문구다", () => {
    const [n] = toNotices([
      body({
        kind: "SERVICE",
        topic: "PHONE_VERIFICATION_RELEASED",
        roomRecordId: null,
        target: null,
      }),
    ])
    expect(n.roomId).toBe("")
    expect(n.repairId).toBeUndefined()
    expect(n.title).toMatch(/번호 인증이 풀렸어요/)
  })
  test("상대가 연결하면 이름 없는 호실 알림 문구이고 이동할 기록은 없다", () => {
    const [n] = toNotices([
      body({ kind: "INFO", topic: "COUNTERPART_CONNECTED", target: null }),
    ])
    expect(n.roomId).toBe("room-1")
    expect(n.repairId).toBeUndefined()
    expect(n.title).toBe("상대가 연결했어요 · 이제 함께 확인할 수 있어요")
  })
  test("상대의 답·상태 변경 알림은 주제마다 문구가 있고 누르면 그 수리 건으로 간다(사유 글은 없음)", () => {
    const titles: Record<string, string> = {
      DEFECT_CONFIRMED: "상대가 하자에 맞아요로 답했어요",
      DEFECT_MORE_REQUESTED: "상대가 하자에 더 필요한 게 있다고 답했어요",
      DEFECT_DISPUTED: "상대가 하자가 사실과 다르다고 답했어요",
      REPAIR_STARTED: "상대가 수리를 시작했어요",
      REPAIR_NOT_DONE: "상대가 아직 안 됐다고 답했어요",
      REPAIR_CLOSE_CONFIRMED: "상대가 수리 종료를 확인했어요",
      CAUSE_NOTE_ANSWERED: "상대가 원인 설명에 답했어요",
      REPAIR_COST_DISPUTED: "상대가 수리비 나누기 안에 이견을 남겼어요",
    }
    for (const [topic, title] of Object.entries(titles)) {
      const [n] = toNotices([
        body({
          kind: "INFO",
          topic,
          target: { kind: "REPAIR_CASE", id: "case-9" },
        }),
      ])
      expect(n.title).toBe(title)
      expect(n.repairId).toBe("case-9")
    }
  })
  test("공유 중단 결과 알림은 접수 창구가 정해지면 창구로 안내하되 일반 의견에 기한을 약속하지 않는다", () => {
    expect(
      sharingStoppedTitle("2026-11-29T16:00:00Z", "privacy@example.test"),
    ).toBe(
      "이 호실 기록 공유를 그만뒀어요 · 11월 30일까지 함께 본 기록은 보관 기간까지 상대에게 남아요 · 다른 의견은 설정(내 계정)의 개인정보·권리 요청 안내에 있는 창구로 보내 주세요",
    )
    expect(
      sharingStoppedTitle("2026-11-29T16:00:00Z", "privacy@example.test"),
    ).not.toMatch(/10일/)
  })
  test("비밀번호가 바뀌면 호실 없는 계정 알림 문구이고 이동할 기록은 없다", () => {
    const [n] = toNotices([
      body({
        kind: "SERVICE",
        topic: "PASSWORD_CHANGED",
        roomRecordId: null,
        target: null,
      }),
    ])
    expect(n.roomId).toBe("")
    expect(n.repairId).toBeUndefined()
    expect(n.title).toBe("비밀번호가 바뀌었어요")
  })
  test("정산 자동 마감 예고는 호실 서비스 안내 문구이고 이동할 기록은 없다(#537)", () => {
    const [n] = toNotices([
      body({ kind: "SERVICE", topic: "AUTOCLOSE_SOON", target: null }),
    ])
    expect(n.roomId).toBe("room-1")
    expect(n.kind).toBe("SERVICE")
    expect(n.repairId).toBeUndefined()
    expect(n.title).toBe("정산이 곧 지금 상태 그대로 마감돼요")
  })
  test("모르는 주제·대상도 빼지 않고 일반 문구로 보인다", () => {
    const list = toNotices([
      body({ id: "a", kind: "INFO", topic: "SOMETHING_NEW", target: null }),
      body({ id: "b", kind: "SERVICE", topic: "OTHER", target: null }),
      body({ id: "c", target: { kind: "UNKNOWN", id: "x" } }),
    ])
    expect(list.map((n) => n.title)).toEqual([
      "새 소식이 있어요",
      "서비스 안내가 있어요",
      "기록 확인 요청이 왔어요",
    ])
  })
  test("사진 지우기 알림은 하루 묶음 개수를 보이고, 개수가 없으면 한 장 문구다", () => {
    const erased = (count?: number | null) =>
      body({ kind: "INFO", topic: "PHOTO_ERASED", target: null, count })
    expect(
      toNotices([erased(1), erased(3), erased(null), erased()]).map(
        (n) => n.title,
      ),
    ).toEqual([
      "상대가 개인정보 때문에 사진을 지웠어요",
      "상대가 개인정보 때문에 사진 3장을 지웠어요",
      "상대가 개인정보 때문에 사진을 지웠어요",
      "상대가 개인정보 때문에 사진을 지웠어요",
    ])
  })
  test("다른 사람의 사진 삭제 요청과 처리 결과를 각각 알린다", () => {
    const photoNotice = (topic: string) =>
      body({ kind: "INFO", topic, target: { kind: "PHOTO", id: "photo-1" } })
    expect(
      toNotices([
        photoNotice("PHOTO_ERASE_REQUESTED"),
        photoNotice("PHOTO_ERASED_ON_REQUEST"),
      ]).map(({ title }) => title),
    ).toEqual([
      "다른 사람이 내가 올린 사진의 삭제를 요청했어요",
      "다른 사람의 요청으로 내가 올린 사진이 지워졌어요",
    ])
  })
  test('공유 그만두기·다시 공유·탈퇴 "이제 보여요" 알림은 건수·이름 없이 보인다(#314)', () => {
    const info = (topic: string, createdAt = "2026-11-29T16:00:00Z") =>
      body({ kind: "INFO", topic, target: null, createdAt })
    expect(
      toNotices([
        info("SHARING_STOPPED"),
        info("COUNTERPART_SHARING_STOPPED"),
        info("COUNTERPART_SHARING_RESUMED"),
        info("COUNTERPART_WITHDRAWN_REVEALED"),
      ]).map((n) => n.title),
    ).toEqual([
      // 16:00Z는 한국 날짜로 다음 날이에요
      // 접수 창구가 정해져(교육용 체험 기간, RIGHTS_CONTACT) 안내에 있는 창구로 보내요. 알림에는 기한을 적지 않아요(OPS-6)
      "이 호실 기록 공유를 그만뒀어요 · 11월 30일까지 함께 본 기록은 보관 기간까지 상대에게 남아요 · 다른 의견은 설정(내 계정)의 개인정보·권리 요청 안내에 있는 창구로 보내 주세요",
      "상대가 이 호실 기록 공유를 그만뒀어요 · 지금까지 함께 본 기록은 그대로 볼 수 있고, 지금부터 남기는 기록은 다시 공유되면 보여요",
      "상대가 이 호실 기록을 다시 공유했어요 · 그만둔 동안의 기록도 보여요",
      "상대가 탈퇴했어요 · 공유를 그만뒀던 동안 남긴 기록도 이제 보여요",
    ])
  })
  test("배열이 아니면 빈 목록", () => {
    expect(toNotices(null)).toEqual([])
  })
})

describe("미확인 알림의 이유(#868, 03 1-4)", () => {
  const unconfirmed = (patch: Partial<InAppNotificationBody> = {}) =>
    body({ kind: "INFO", topic: "REQUEST_UNCONFIRMED", ...patch })
  test("연결 전 상대면 72시간이 아니라 아직 연결하지 않았다고 말해요", () => {
    const [n] = toNotices([unconfirmed({ soloReason: "NOT_CONNECTED" })])
    expect(n.title).toBe("확인 요청 · 확인 없음 · 당시 연결 전이었어요")
    expect(n.title).not.toContain("72시간")
  })
  test("연결한 상대가 답하지 않았거나 이유가 없는 예전 알림·모르는 이유는 기존 문구 그대로예요", () => {
    for (const soloReason of [
      "UNCONFIRMED",
      null,
      undefined,
      "FUTURE_REASON",
    ]) {
      const [n] = toNotices([
        unconfirmed({
          soloReason: soloReason as InAppNotificationBody["soloReason"],
        }),
      ])
      expect(n.title).toBe("확인 요청에 72시간 동안 답이 오지 않았어요")
    }
  })
})

describe("거주 종료 안내(#821, 08 부록)", () => {
  // 알림 시각 2026-12-01T15:30Z = 한국 12월 2일, 마감 예정 2027-03-01T15:30Z = 3월 2일
  const ended = (over: Partial<Parameters<typeof body>[0]> = {}) =>
    toNotices([
      body({
        kind: "SERVICE",
        topic: "RESIDENCE_ENDED",
        target: null,
        createdAt: "2026-12-01T15:30:00Z",
        autocloseDueAt: "2027-03-01T15:30:00Z",
        closedRequestCount: 2,
        ...over,
      }),
    ])[0]

  test("닫힌 확인 요청 수와 마감 예정일을 담은 문장이고 이동할 기록은 없다", () => {
    const n = ended()
    expect(n.title).toBe(
      "12월 2일 거주 종료됐어요. 이제 정산을 마무리해요. 기다리던 확인 요청 2건은 거주 종료로 닫혔어요(하자에 대한 의견은 정산이 끝나기 전까지 남길 수 있어요). 돈 문제는 정산 항목으로 올려 주세요. 3월 2일에는 지금 상태 그대로 마감돼요.",
    )
    expect(n.repairId).toBeUndefined()
    expect(n.topic).toBe("RESIDENCE_ENDED")
  })

  test("날짜는 알림 시각이 아니라 거주 종료 시각이에요(한국 자정을 사이에 둔 경우)", () => {
    // 거주 종료 14:59:59.999Z = 12월 1일 23:59, 알림 15:00:00.010Z = 12월 2일
    const n = ended({
      endedAt: "2026-12-01T14:59:59.999Z",
      createdAt: "2026-12-01T15:00:00.010Z",
    })
    expect(n.title.startsWith("12월 1일 거주 종료됐어요.")).toBe(true)
  })

  test("닫힌 건수가 0이면 그 문장을 빼요", () => {
    expect(ended({ closedRequestCount: 0 }).title).toBe(
      "12월 2일 거주 종료됐어요. 이제 정산을 마무리해요. 돈 문제는 정산 항목으로 올려 주세요. 3월 2일에는 지금 상태 그대로 마감돼요.",
    )
  })

  test("정산 완료 뒤(마감 예정일 없음)에는 날짜 문장을 빼고 나머지는 그대로예요", () => {
    expect(ended({ autocloseDueAt: null }).title).toBe(
      "12월 2일 거주 종료됐어요. 이제 정산을 마무리해요. 기다리던 확인 요청 2건은 거주 종료로 닫혔어요(하자에 대한 의견은 정산이 끝나기 전까지 남길 수 있어요). 돈 문제는 정산 항목으로 올려 주세요.",
    )
  })

  test("이전 서버(두 칸 없음)면 건수·날짜 문장 없이 보여요", () => {
    const n = toNotices([
      body({
        kind: "SERVICE",
        topic: "RESIDENCE_ENDED",
        target: null,
        createdAt: "2026-12-01T15:30:00Z",
      }),
    ])[0]
    expect(n.title).toBe(
      "12월 2일 거주 종료됐어요. 이제 정산을 마무리해요. 돈 문제는 정산 항목으로 올려 주세요.",
    )
  })
})

describe("HTTP 알림 API", () => {
  test("알림 목록과 읽음 처리, 안 읽은 수 조회를 서버로 보낸다", () => {
    expect(isConnected("GET", "/api/me/notifications")).toBe(true)
    expect(isConnected("POST", "/api/me/notifications/n1/read")).toBe(true)
    expect(isConnected("POST", "/api/me/notifications/a/b/read")).toBe(false)
    expect(isConnected("GET", "/api/me/notifications/unread-count")).toBe(true)
  })
  test("목록을 받는 것은 읽음을 보내지 않고, 연 알림 한 건만 읽음을 보낸다", async () => {
    const fetch = vi.fn(async (url: string, init?: RequestInit) => {
      if ((init?.method ?? "GET") === "GET")
        return new Response(
          JSON.stringify([body(), body({ id: "n2", read: true })]),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      return new Response(null, { status: 204 })
    })
    vi.stubGlobal("fetch", fetch)
    const api = createHttpApi(createHttpClient({ baseUrl: "" }))
    const s = { accountId: "member-1" }

    const list = await api.listNotifications(s)
    expect(list.map((n) => n.id)).toEqual(["n1", "n2"])
    expect(fetch).toHaveBeenCalledTimes(1)
    expect(fetch.mock.calls[0][0]).toBe("/api/me/notifications")

    await api.readNotification(s, "n1")
    expect(fetch).toHaveBeenCalledTimes(2)
    expect(fetch.mock.calls[1][0]).toBe("/api/me/notifications/n1/read")
    expect(fetch.mock.calls[1][1]?.method).toBe("POST")
  })
})

describe("확인 카드 서버 연결 전의 홈", () => {
  const notices: Notice[] = [
    {
      id: "n1",
      roomId: "room-1",
      title: "수리 건 확인 요청이 왔어요",
      read: false,
      kind: "RESPONSE",
      repairId: "case-1",
    },
  ]
  test("숫자 0을 보이지 않고 응답 필요 알림을 대신 보이며, 눌러도 읽음이 아니라 기록으로만 간다", () => {
    const onOpenNotice = vi.fn()
    render(
      <ConfirmCard
        accountId="member-1"
        cards={[]}
        connected={false}
        onSend={async () => []}
        onOpenRecord={() => {}}
        responseNotices={notices}
        onOpenNotice={onOpenNotice}
      />,
    )
    expect(screen.queryByText("0")).toBeNull()
    expect(screen.getByText("수리 건 확인 요청이 왔어요")).toBeTruthy()
    fireEvent.click(
      screen.getByRole("button", {
        name: "수리 건 확인 요청이 왔어요 기록 보기",
      }),
    )
    expect(onOpenNotice).toHaveBeenCalledWith(notices[0])
  })
  test("연결되면 그대로 카드 수를 센다", () => {
    render(
      <ConfirmCard
        accountId="member-1"
        cards={[]}
        connected
        onSend={async () => []}
        onOpenRecord={() => {}}
      />,
    )
    expect(screen.getByText("0")).toBeTruthy()
  })
})

describe("모두 읽음과 알림 받기 실패", () => {
  test("모두 읽음은 응답 필요 알림을 읽지 않는다(열어 볼 때만 읽음)", async () => {
    const posted: string[] = []
    const fetch = vi.fn(async (url: string, init?: RequestInit) => {
      if ((init?.method ?? "GET") === "GET")
        return new Response(
          JSON.stringify([
            body({ id: "resp" }),
            body({ id: "info", kind: "INFO", topic: "REPAIR_PHOTO_ADDED" }),
            body({
              id: "old",
              kind: "INFO",
              topic: "REPAIR_PHOTO_ADDED",
              read: true,
            }),
          ]),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      posted.push(url)
      return new Response(null, { status: 204 })
    })
    vi.stubGlobal("fetch", fetch)
    const api = createHttpApi(createHttpClient({ baseUrl: "" }))

    await api.readAllNotifications({ accountId: "member-1" })

    expect(posted).toEqual(["/api/me/notifications/info/read"])
  })
  test("알림을 받지 못해도 호실 받기는 실패하지 않는다", async () => {
    const request = (async (_method: string, path: string) => {
      if (path === endpoints.notifications)
        throw new ApiError({ status: 500, code: "INTERNAL", detail: "x" })
      if (path.startsWith("/api/rooms")) return { items: [], nextCursor: null }
      if (path.startsWith("/api/invitations")) return []
      throw new Error("unexpected " + path)
    }) as HttpRequest
    const records = createHttpRecords(request)
    await expect(
      records.load({ accountId: "member-1" }),
    ).resolves.toBeUndefined()
    expect(records.getSnapshot().notices).toEqual([])
  })
})
