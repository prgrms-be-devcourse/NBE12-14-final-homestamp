import { expect, test } from "vitest"
import { createHttpRecords } from "../src/api/http-records"
import {
  settlementFromDetail,
  type SettlementDetailBody,
  type SettlementItemBody,
  type SettlementTransferBody,
} from "../src/api/http-settlement-view"
import { httpAvailableActions } from "../src/api/http-available-actions"
import { paymentEditRequest } from "../src/features/repair/correction-requests"
import { isConnected } from "../src/api/connected"
import { ApiError } from "../src/api/errors"
import type { HttpRequest } from "../src/api/http-client"
import { endpoints } from "../src/api/endpoints"
import {
  post,
  proposalIdOf,
  settlementIdIn,
  settlementIdOf,
  transferDirection,
  type RecordChange,
} from "../src/api/records"
import type { Room } from "../src/data/demo"

// 정산 API 연결(06 4-8, #442): 호실의 정산 받기, 열기, 끝내기 주소
const s = { accountId: "dev-tenant" }
const ROOM = "302"
const SETTLEMENT = "0193a000-0000-7000-8000-0000000000aa"

const settlement = (
  over: Partial<SettlementDetailBody> = {},
): SettlementDetailBody => ({
  id: SETTLEMENT,
  roomRecordId: ROOM,
  mySide: "TENANT",
  depositStatus: "PENDING",
  snapshotNo: 3,
  createdAt: "2026-11-27T00:00:00Z",
  unansweredForMe: 2,
  finishRequestedBy: null,
  availableActions: [],
  transfers: [],
  confirmedRefund: 0,
  confirmedExtra: 0,
  ...over,
})
const transfer = (
  over: Partial<SettlementTransferBody> = {},
): SettlementTransferBody => ({
  id: "t-1",
  direction: "REFUND",
  recordedBySide: "LANDLORD",
  amount: 9_845_000,
  paidOn: "2026-11-27",
  versionNo: 1,
  response: "PENDING",
  confirmedAmount: null,
  sameAsTransferId: null,
  receiptConfirmedAt: null,
  createdAt: "2026-11-27T01:00:00Z",
  corrections: [],
  availableActions: ["respond", "corrections"],
  ...over,
})
const roomDetail = {
  id: ROOM,
  alias: "302호",
  region: {
    code: "1144012400",
    sido: "서울특별시",
    sigungu: "마포구",
    dong: "연남동",
  },
  moveInDate: "2026-03-01",
  status: "ENDED",
  mySide: "TENANT",
  createdBySide: "TENANT",
  myStatus: "CONNECTED",
  counterpartStatus: "CONNECTED",
  joinedAway: false,
  asOf: null,
  createdAt: "2026-11-01T00:00:00Z",
  availableActions: [],
}
const notFound = () =>
  new ApiError({ status: 404, code: "NOT_FOUND", detail: "찾을 수 없어요" })

// 호실 하나와 그 정산을 주는 가짜 서버. opened가 거짓이면 호실의 정산은 404예요
function fakeServer(opts: {
  opened?: boolean
  detail?: SettlementDetailBody
  fail?: ApiError
  settlementFail?: Error
}) {
  const calls: { method: string; path: string; body?: unknown }[] = []
  const request = (async (
    method: string,
    path: string,
    o?: { body?: unknown },
  ) => {
    calls.push({ method, path, body: o?.body })
    if (method === "POST") {
      if (opts.fail) throw opts.fail
      if (path === endpoints.openSettlement(ROOM)) {
        opts.opened = true
        return { id: SETTLEMENT }
      }
      return undefined
    }
    if (path.startsWith(`${endpoints.rooms}?`))
      return { items: [{ ...roomDetail, nextStep: "NONE" }], nextCursor: null }
    if (path === endpoints.room(ROOM)) return roomDetail
    if (path.startsWith(endpoints.repairCases(ROOM)))
      return { asOf: null, mySide: "TENANT", items: [], nextCursor: null }
    if (path === endpoints.timeline(ROOM))
      return { mySide: "TENANT", asOf: null, items: [] }
    if (path === endpoints.openSettlement(ROOM)) {
      if (opts.settlementFail) throw opts.settlementFail
      if (!opts.opened) throw notFound()
      return opts.detail ?? settlement()
    }
    if (path === endpoints.notifications) return []
    if (path === endpoints.invitations) return []
    throw new Error(`모르는 주소: ${path}`)
  }) as HttpRequest
  return { calls, request }
}
const change = (request: RecordChange["request"]): RecordChange => ({
  request,
  role: "임차인",
  text: "정산 · 시험",
  update: () => {},
  options: { roomId: ROOM },
})
const roomOf = (records: ReturnType<typeof createHttpRecords>) =>
  records.getSnapshot().rooms.find((r) => r.id === ROOM) as Room

test("서버 정산을 화면 모델로 바꾼다: 버튼은 연결한 보증금·항목·송금·끝내기 행동만 남긴다", () => {
  expect(
    settlementFromDetail(
      settlement({
        availableActions: [
          "transfers",
          "finish-confirm",
          "finish-not-yet",
          "items",
          "x",
        ],
        confirmedRefund: 9_800_000,
        confirmedExtra: 30_000,
      }),
    ),
  ).toEqual({
    id: SETTLEMENT,
    depositStatus: "PENDING",
    snapshotNo: 3,
    createdAt: "2026-11-27T00:00:00Z",
    unansweredForMe: 2,
    finishRequestedBy: null,
    depositAgreed: null,
    depositWaiting: null,
    items: [],
    // 옛 응답(#487 전)이면 후보는 비고 세 칸 계산은 null
    candidates: [],
    sheet: null,
    availableActions: [
      "transfers",
      "finish-confirm",
      "finish-not-yet",
      "items",
    ],
    transfers: [],
    confirmedRefund: 9_800_000,
    confirmedExtra: 30_000,
  })
})

test("SET-2a·3a 서버가 센 후보와 계산 금액을 화면 모델로 옮긴다", () => {
  const state = settlementFromDetail(
    settlement({
      candidates: [
        { repairCaseId: "r-1", direction: "ADD", amount: 65_000 },
        { repairCaseId: "r-2", direction: "DEDUCT", amount: 30_000 },
      ],
      sheet: {
        agreedItemIds: ["i-1"],
        pendingItemIds: ["i-2"],
        undecidedRepairCaseIds: ["r-3"],
        disputeItemIds: [],
        calculatedAmount: 10_065_000,
        referenceAmount: null,
        openDeduct: 150_000,
        openAdd: 0,
      },
    }),
  )
  expect(state.candidates).toEqual([
    { repairId: "r-1", amount: 65_000, from: "임대인", owedTo: "임차인" },
    { repairId: "r-2", amount: 30_000, from: "임차인", owedTo: "임대인" },
  ])
  expect(state.sheet).toEqual({
    undecidedRepairIds: ["r-3"],
    calculatedAmount: 10_065_000,
    referenceAmount: null,
    openDeduct: 150_000,
    openAdd: 0,
  })
})

test("서버 정산의 끝내기 요청을 보낸 측을 화면 역할로 바꾼다(없으면 null)", () => {
  expect(
    settlementFromDetail(settlement({ finishRequestedBy: "LANDLORD" }))
      .finishRequestedBy,
  ).toBe("임대인")
  expect(
    settlementFromDetail(settlement({ finishRequestedBy: "TENANT" }))
      .finishRequestedBy,
  ).toBe("임차인")
  expect(settlementFromDetail(settlement()).finishRequestedBy).toBeNull()
})

test("서버 송금을 화면 모델로 바꾼다: 방향·기록한 측·받은 쪽 기록·묶인 송금·버튼(respond·corrections)", () => {
  const [sent, received] = settlementFromDetail(
    settlement({
      transfers: [
        transfer({ response: "DISPUTE" }),
        transfer({
          id: "t-2",
          recordedBySide: "TENANT",
          amount: 9_800_000,
          sameAsTransferId: "t-1",
          availableActions: [],
        }),
      ],
    }),
  ).transfers
  expect(sent).toEqual({
    id: "t-1",
    by: "임대인",
    amount: 9_845_000,
    direction: "반환",
    at: "2026-11-27",
    confirmed: false,
    server: {
      versionNo: 1,
      response: "DISPUTE",
      byReceiver: false,
      confirmedAmount: null,
      sameAsTransferId: null,
      availableActions: ["respond", "corrections"],
      corrections: [],
    },
  })
  // 세입자가 남긴 반환 = [받았어요(혼자)]
  expect(received.server).toMatchObject({
    byReceiver: true,
    sameAsTransferId: "t-1",
  })
  expect(httpAvailableActions.transfer(sent, "임차인")).toEqual([
    "respond",
    "corrections",
  ])
  expect(
    httpAvailableActions.transfer(sent, "임차인", { readOnly: true }),
  ).toEqual([])
})

test("송금의 고친 내용을 지불의 고친 내용과 같은 모양으로 옮긴다(이전 값은 지금 금액, 행동은 서버가 준 것만)", () => {
  const [t] = settlementFromDetail(
    settlement({
      transfers: [
        transfer({
          confirmedAmount: 9_845_000,
          corrections: [
            {
              id: "c-1",
              field: "amount",
              newValue: 9_485_000,
              requestedBySide: "LANDLORD",
              reason: "잘못 적었어요",
              status: "WAITING",
              answer: "PENDING",
              answerReason: null,
              answeredAt: null,
              closedReason: null,
              createdAt: "2026-11-28T01:00:00Z",
              responses: [],
            },
          ],
        }),
      ],
    }),
  ).transfers
  expect(t.server?.corrections).toMatchObject([
    {
      id: "c-1",
      by: "임대인",
      field: "금액",
      from: "9845000",
      to: "9485000",
      reason: "잘못 적었어요",
      status: "확인 대기",
      // 서버(CorrectionView)가 고친 내용마다 행동을 주지 않아 버튼이 없어요
      availableActions: [],
    },
  ])
  expect(
    httpAvailableActions.correction(t.server!.corrections[0], "임차인", []),
  ).toEqual([])
})

test("송금 고치기는 POST /api/corrections로 SETTLEMENT_TRANSFER의 바뀐 칸만 보낸다", () => {
  expect(isConnected("POST", endpoints.corrections)).toBe(true)
  expect(
    paymentEditRequest(
      { id: "t-1", amount: 9_845_000, paidOn: "2026-11-27" },
      [],
      { amount: 9_485_000, paidOn: "2026-11-27" },
      "",
      "SETTLEMENT_TRANSFER",
    ),
  ).toEqual(
    post(endpoints.corrections, {
      targetKind: "SETTLEMENT_TRANSFER",
      targetId: "t-1",
      changes: [{ field: "amount", newValue: 9_485_000 }],
      reason: null,
    }),
  )
})

test("송금 기록·응답은 06 4-8 모양으로 보낸다(방향 REFUND/EXTRA, 본 판 번호)", async () => {
  const server = fakeServer({ opened: true })
  const records = createHttpRecords(server.request)
  await records.load(s)
  await records.loadSettlement(s, ROOM)
  const sid = settlementIdIn(roomOf(records))
  await records.send(
    s,
    change(
      post(endpoints.settlementAction(sid, "transfers"), {
        direction: transferDirection("반환"),
        amount: 9_800_000,
        paidOn: "2026-11-27",
        sameAsTransferId: "t-1",
      }),
    ),
  )
  await records.send(
    s,
    change(
      post(endpoints.transferRespond("t-1"), {
        answer: "ACK",
        seenVersionNo: 1,
      }),
    ),
  )
  expect(server.calls.filter((c) => c.method === "POST")).toEqual([
    {
      method: "POST",
      path: `/api/settlements/${SETTLEMENT}/transfers`,
      body: {
        direction: "REFUND",
        amount: 9_800_000,
        paidOn: "2026-11-27",
        sameAsTransferId: "t-1",
      },
    },
    {
      method: "POST",
      path: "/api/settlement-transfers/t-1/respond",
      body: { answer: "ACK", seenVersionNo: 1 },
    },
  ])
  expect(transferDirection("추가 송금")).toBe("EXTRA")
})

const settlementGets = (calls: { method: string; path: string }[]) =>
  calls.filter(
    (c) => c.method === "GET" && c.path === endpoints.openSettlement(ROOM),
  ).length

test("홈에서는 정산을 받지 않는다: 호실 목록·호실 받기는 정산 상세를 부르지 않고 settlement는 undefined다(#509)", async () => {
  const server = fakeServer({ opened: true })
  const records = createHttpRecords(server.request)
  await records.load(s)
  await records.loadRoom(s, ROOM)
  expect(settlementGets(server.calls)).toBe(0)
  expect(roomOf(records).settlement).toBeUndefined()
  // 받기 전이라 버튼이 없어요
  expect(httpAvailableActions.settlement(roomOf(records), "임차인")).toEqual([])
})

test("정산 화면에 들어가면 그 호실의 정산을 받고, 아직 열지 않았으면(404) null이다", async () => {
  const opts = { opened: false }
  const records = createHttpRecords(fakeServer(opts).request)
  await records.load(s)
  // 아직 열지 않은 정산은 그릴 정산이 없어 "none"(모은 문자 링크의 한 건 열람을 적지 않음, #678)
  expect(await records.loadSettlement(s, ROOM)).toBe("none")
  expect(roomOf(records).settlement).toBeNull()

  opts.opened = true
  expect(await records.loadSettlement(s, ROOM)).toBe("loaded")
  expect(roomOf(records).settlement?.id).toBe(SETTLEMENT)
  expect(settlementIdIn(roomOf(records))).toBe(SETTLEMENT)
  // 뒤에 호실을 다시 받아도 받아 둔 정산을 둬요
  await records.load(s)
  await records.loadRoom(s, ROOM)
  expect(roomOf(records).settlement?.id).toBe(SETTLEMENT)
})

test("호실보다 정산을 먼저 받아도(정산 화면으로 바로 들어옴) 호실을 받으면 그 정산을 붙인다", async () => {
  const records = createHttpRecords(fakeServer({ opened: true }).request)
  await records.loadSettlement(s, ROOM)
  await records.loadRoom(s, ROOM)
  expect(roomOf(records).settlement?.id).toBe(SETTLEMENT)
})

test("정산 받기가 실패하면 앞서 받은 정산을 두고 던지지 않는다", async () => {
  const opts: { opened: boolean; settlementFail?: Error } = { opened: true }
  const records = createHttpRecords(fakeServer(opts).request)
  await records.load(s)
  await records.loadSettlement(s, ROOM)
  opts.settlementFail = new Error("연결 끊김")
  // 앞서 받은 정산은 두지만 이번에는 받지 못했다고 알린다(그 정산으로 열람을 적지 않음, #678)
  expect(await records.loadSettlement(s, ROOM)).toBe("failed")
  expect(roomOf(records).settlement?.id).toBe(SETTLEMENT)
})

test("송금·끝내기 뒤에는 그 호실의 정산만 다시 받는다", async () => {
  const server = fakeServer({
    opened: true,
    detail: settlement({ availableActions: ["transfers", "finish"] }),
  })
  const records = createHttpRecords(server.request)
  await records.load(s)
  await records.loadSettlement(s, ROOM)
  const sid = settlementIdIn(roomOf(records))
  const before = settlementGets(server.calls)
  await records.send(
    s,
    change(
      post(endpoints.settlementAction(sid, "transfers"), {
        direction: "REFUND",
        amount: 1,
        paidOn: "2026-11-30",
      }),
    ),
  )
  expect(settlementGets(server.calls)).toBe(before + 1)
  await records.send(s, change(post(endpoints.settlementAction(sid, "finish"))))
  expect(settlementGets(server.calls)).toBe(before + 2)
})

test("정산을 받지 않은 호실의 다른 행동 뒤에는 정산을 받지 않는다", async () => {
  const server = fakeServer({ opened: true })
  const records = createHttpRecords(server.request)
  await records.load(s)
  await records.send(s, change(post(endpoints.proposalAction("p-1", "agree"))))
  expect(settlementGets(server.calls)).toBe(0)
})

test("정산 열기를 보낸 뒤 호실의 정산을 다시 받는다", async () => {
  const opts = { opened: false }
  const server = fakeServer(opts)
  const records = createHttpRecords(server.request)
  await records.load(s)
  const made = await records.send(
    s,
    change(post(endpoints.openSettlement(ROOM))),
  )
  expect(made.id).toBe(SETTLEMENT)
  expect(server.calls.find((c) => c.method === "POST")).toMatchObject({
    path: `/api/rooms/${ROOM}/settlement`,
    body: undefined,
  })
  expect(roomOf(records).settlement?.id).toBe(SETTLEMENT)
})

test("상대가 먼저 열었으면(SETTLEMENT_EXISTS) 그 정산을 다시 받아 열고 안내한다", async () => {
  const exists = new ApiError({
    status: 409,
    code: "SETTLEMENT_EXISTS",
    detail: "이미 시작된 점검(정산)이 있어요. 그쪽으로 열게요",
  })
  const opts = { opened: false, fail: exists }
  const records = createHttpRecords(fakeServer(opts).request)
  await records.load(s)
  await records.loadSettlement(s, ROOM)
  expect(roomOf(records).settlement).toBeNull()

  opts.opened = true
  await expect(
    records.send(s, change(post(endpoints.openSettlement(ROOM)))),
  ).rejects.toBe(exists)
  expect(roomOf(records).settlement?.id).toBe(SETTLEMENT)
})

test("정산을 아직 받지 못했으면 자리표 주소로 끝내기를 보내지 않는다", async () => {
  const server = fakeServer({ opened: false })
  const records = createHttpRecords(server.request)
  await records.load(s)
  await expect(
    records.send(
      s,
      change(
        post(endpoints.settlementAction(settlementIdOf(ROOM), "finish"), {}),
      ),
    ),
  ).rejects.toMatchObject({ code: "SETTLEMENT_NOT_LOADED" })
  expect(server.calls.some((c) => c.method === "POST")).toBe(false)
})

test("버튼은 서버가 준 것만 꺼내고, 읽기만 하는 화면이면 비운다", async () => {
  const records = createHttpRecords(
    fakeServer({
      opened: true,
      detail: settlement({ availableActions: ["finish"] }),
    }).request,
  )
  await records.load(s)
  await records.loadSettlement(s, ROOM)
  const room = roomOf(records)
  expect(httpAvailableActions.settlement(room, "임차인")).toEqual(["finish"])
  expect(
    httpAvailableActions.settlement(room, "임차인", { readOnly: true }),
  ).toEqual([])
})

// 송금 고치기는 고치기 주소(POST /api/corrections)가 수리 건 고치기로 연결됐지만(#345), 정산 화면에 아직 버튼이 없어요
test("연결한 정산 API만 서버로 보낸다(초대는 연결 전)", () => {
  expect(isConnected("POST", endpoints.openSettlement(ROOM))).toBe(true)
  expect(isConnected("GET", endpoints.openSettlement(ROOM))).toBe(true)
  expect(isConnected("GET", endpoints.settlement(SETTLEMENT))).toBe(true)
  for (const a of [
    "finish",
    "finish/confirm",
    "finish/not-yet",
    "finish/alone",
    "transfers",
  ] as const)
    expect(isConnected("POST", endpoints.settlementAction(SETTLEMENT, a))).toBe(
      true,
    )
  for (const a of ["deposit-proposals", "items"] as const)
    expect(isConnected("POST", endpoints.settlementAction(SETTLEMENT, a))).toBe(
      true,
    )
  expect(
    isConnected("POST", endpoints.settlementAction(SETTLEMENT, "invite")),
  ).toBe(false)
  for (const a of ["exclude", "proposals"] as const)
    expect(isConnected("POST", endpoints.settlementItemAction("i1", a))).toBe(
      true,
    )
  for (const a of ["agree", "dispute", "withdraw"] as const)
    expect(isConnected("POST", endpoints.proposalAction("p1", a))).toBe(true)
  // 역제안 주소는 없어졌어요(06 변경 기록 2026-11-29)
  expect(isConnected("POST", endpoints.proposalAction("p1", "counter"))).toBe(
    false,
  )
  expect(isConnected("POST", endpoints.transferRespond("t"))).toBe(true)
})

// 보증금·정산 항목 연결(06 4-8, SET-1·2, #607)
const item = (over: Partial<SettlementItemBody> = {}): SettlementItemBody => ({
  id: "i-1",
  source: "MANUAL",
  repairCaseId: null,
  category: "관리비",
  status: "PENDING",
  createdAt: "2026-11-28T00:00:00Z",
  agreed: null,
  waiting: {
    proposalId: "p-1",
    exclude: false,
    terms: { direction: "DEDUCT", amount: 120_000, reason: "퇴거 월" },
    proposedBySide: "LANDLORD",
    proposedAt: "2026-11-28T00:00:00Z",
    availableActions: ["agree", "dispute"],
  },
  last: null,
  availableActions: [],
  ...over,
})

test("보증금: 둘 다 확인한 금액·답 기다리는 금액과 그 답(agree·dispute)을 정산 행동으로 옮긴다", () => {
  const v = settlementFromDetail(
    settlement({
      depositStatus: "PENDING",
      deposit: {
        agreedAmount: 10_000_000,
        waiting: {
          proposalId: "dp-1",
          amount: 12_000_000,
          proposedBySide: "LANDLORD",
          proposedAt: "2026-11-28T00:00:00Z",
          availableActions: ["agree", "dispute"],
        },
      },
      availableActions: ["transfers"],
    }),
  )
  expect(v.depositAgreed).toBe(10_000_000)
  expect(v.depositWaiting).toMatchObject({
    id: "dp-1",
    by: "임대인",
    amount: 12_000_000,
    status: "합의 대기",
  })
  expect(v.availableActions).toEqual([
    "transfers",
    "deposit-agree",
    "deposit-dispute",
  ])
  expect(settlementFromDetail(settlement()).depositWaiting).toBeNull()
})

test("정산 항목: 기다리는 안의 금액·방향·제안한 측과 답 행동, 안 ID를 옮긴다", () => {
  const [s] = settlementFromDetail(settlement({ items: [item()] })).items
  expect(s).toMatchObject({
    id: "i-1",
    roomId: ROOM,
    title: "관리비",
    amount: 120_000,
    direction: "차감",
    status: "합의 대기",
    by: "임대인",
    reason: "퇴거 월",
    availableActions: ["agree", "dispute"],
    server: { proposalId: "p-1" },
  })
  expect(httpAvailableActions.settlementItem(s, "임차인")).toEqual([
    "agree",
    "dispute",
  ])
})

test("정산 항목: 빼기 안이 기다리면 빼기 제안으로, 그 답은 빼기 쪽 행동 이름으로 바꾼다", () => {
  const [s] = settlementFromDetail(
    settlement({
      items: [
        item({
          status: "AGREED",
          agreed: { direction: "ADD", amount: 50_000, reason: "청소비 반환" },
          waiting: {
            proposalId: "p-x",
            exclude: true,
            terms: { direction: "ADD", amount: 50_000, reason: "중복" },
            proposedBySide: "TENANT",
            proposedAt: "2026-11-29T00:00:00Z",
            availableActions: ["withdraw"],
          },
          availableActions: ["exclude", "proposals"],
        }),
      ],
    }),
  ).items
  expect(s).toMatchObject({
    amount: 50_000,
    direction: "가산",
    status: "합의됨",
    excludeProposal: { by: "임차인", reason: "중복" },
    availableActions: ["exclude", "proposals", "exclude-withdraw"],
    server: { proposalId: "p-x" },
  })
  expect(s.proposalReason).toBeUndefined()
})

test("정산 항목: 합의 뒤 바꾸자는 안은 합의 금액을 두고 따로 적고, 제외된 항목은 뺀 항목으로 둔다", () => {
  const [changed, excluded] = settlementFromDetail(
    settlement({
      items: [
        item({
          status: "AGREED",
          agreed: { direction: "DEDUCT", amount: 100_000, reason: "도배" },
          waiting: {
            proposalId: "p-c",
            exclude: false,
            terms: { direction: "DEDUCT", amount: 80_000, reason: "일부만" },
            proposedBySide: "TENANT",
            proposedAt: "2026-11-29T00:00:00Z",
            availableActions: [],
          },
        }),
        item({
          id: "i-2",
          status: "EXCLUDED",
          waiting: null,
          last: {
            proposalId: "p-e",
            exclude: true,
            terms: { direction: "DEDUCT", amount: 30_000, reason: "중복" },
            proposedBySide: "LANDLORD",
            proposedAt: "2026-11-29T00:00:00Z",
          },
        }),
      ],
    }),
  ).items
  expect(changed).toMatchObject({ amount: 100_000, status: "합의됨" })
  expect(changed.proposalReason).toBe("바꾸자는 안 −80,000원 · 일부만")
  expect(excluded.excluded).toBe(true)
  expect(excluded.server).toEqual({})
})

test("정산을 받으면 정산 항목을 정산 항목 목록(settlements)으로 옮긴다", async () => {
  const { request } = fakeServer({
    opened: true,
    detail: settlement({ items: [item()] }),
  })
  const records = createHttpRecords(request)
  await records.loadRoom(s, ROOM)
  expect(records.getSnapshot().settlements).toEqual([])
  await records.loadSettlement(s, ROOM)
  expect(records.getSnapshot().settlements.map((x) => x.id)).toEqual(["i-1"])
})

test("정산 항목·보증금 행동은 서버 안 ID로 보내고, 자리표 안 ID(수리 건 부담)는 보내지 않는다", async () => {
  const { request, calls } = fakeServer({ opened: true })
  const records = createHttpRecords(request)
  await records.loadRoom(s, ROOM)
  await records.send(s, change(post(endpoints.proposalAction("p-1", "agree"))))
  expect(calls.filter((c) => c.method === "POST").map((c) => c.path)).toEqual([
    endpoints.proposalAction("p-1", "agree"),
  ])
  await expect(
    records.send(
      s,
      change(post(endpoints.proposalAction(proposalIdOf("c-1"), "agree"))),
    ),
  ).rejects.toMatchObject({ code: "NOT_CONNECTED" })
})
