import { describe, expect, test } from "vitest"
import {
  photoIdsOf,
  repairFromDetail,
  type RepairCaseDetailBody,
  type ServerMoney,
  type ServerPayment,
} from "../src/api/http-repair-view"
import { paymentParties, proposalBody } from "../src/api/repair-money-bodies"

// 수리 건 상세의 수리비 칸(06 4-6 money, #545) → 화면 모델, 지불·부담 제안 본문(06 4-6)
const body = (money: ServerMoney): RepairCaseDetailBody => ({
  id: "c1",
  roomRecordId: "r1",
  mySide: "LANDLORD",
  registeredBy: "TENANT",
  status: "IN_PROGRESS",
  closeRequestedBy: null,
  closedBy: null,
  closeObjection: null,
  solo: false,
  createdAt: "2026-11-25T16:30:00Z",
  asOf: null,
  content: {
    no: 1,
    roomPartId: "p1",
    partName: "세면대",
    title: "수전에서 물이 새요",
    description: null,
  },
  defect: { ack: "ACK", nextRerequestAt: null },
  money,
  photos: [],
  causeNotes: [],
  progressNotes: [],
  availableActions: [],
})
const payment = (patch: Partial<ServerPayment> = {}): ServerPayment => ({
  id: "pay1",
  payer: { kind: "TENANT" },
  payee: { kind: "VENDOR" },
  amount: 50000,
  paidOn: "2026-11-26",
  recordedBySide: "TENANT",
  versionNo: 2,
  response: "PENDING",
  createdAt: "2026-11-26T01:00:00Z",
  availableActions: ["respond", "corrections"],
  ...patch,
})
const lines = [
  { kind: "TENANT" as const, amount: 20000 },
  { kind: "LANDLORD" as const, thirdPartyLabel: null, amount: 30000 },
]

describe("수리비 칸을 화면 모델로 바꿔요", () => {
  test("#545 전 서버(status만)면 수리비·지불 버튼을 붙이지 않아요", () => {
    const { repair } = repairFromDetail(body({ status: "AGREED" }))
    expect(repair.moneyServer).toBeUndefined()
    expect(repair.payments).toBeUndefined()
    expect(repair.moneyStatus).toBe("합의됨")
  })

  test("지불: 판 번호·응답·낸 사람·받는 사람과 서버 행동을 옮겨요", () => {
    const { repair } = repairFromDetail(
      body({
        status: "UNDECIDED",
        confirmedTotal: 0,
        payments: [
          payment(),
          payment({
            id: "pay2",
            payer: { kind: "LANDLORD" },
            payee: { kind: "COUNTERPART" },
            response: "DISPUTE",
            recordedBySide: "LANDLORD",
          }),
          payment({
            id: "pay3",
            payer: { kind: "THIRD_PARTY", label: "윗집" },
            payee: { kind: "THIRD_PARTY", label: null },
            response: "ACK",
            confirmedAmount: 50000,
          }),
        ],
        availableActions: ["payments"],
      }),
    )
    const [a, b, c] = repair.payments!
    expect(a).toMatchObject({
      by: "임차인",
      payer: "임차인",
      payee: "업체",
      version: 2,
      confirmed: false,
      // 고치기(corrections)도 서버 행동 그대로 옮겨요(#668)
      availableActions: ["respond", "corrections"],
      corrections: [],
    })
    expect(a.disputes).toBeUndefined()
    // 상대 당사자(COUNTERPART)는 낸 사람의 상대예요
    expect(b).toMatchObject({ payer: "임대인", payee: "임차인" })
    // 서버가 사유·시각을 주지 않으면 종류만 남겨요
    expect(b.disputes).toEqual([
      { by: "임차인", reason: "", at: "", kind: "이견" },
    ])
    expect(c).toMatchObject({
      payer: "제3자",
      payerLabel: "윗집",
      payee: "제3자",
      confirmed: true,
    })
    expect(c.payeeLabel).toBeUndefined()
    expect(repair.moneyServer).toEqual({
      actions: ["payments"],
      proposalActions: [],
      confirmedTotal: 0,
    })
  })

  test("지불의 도장(stamped)과 다음 다시 요청 시각을 옮겨요(#709). 마지막 보충 시각은 다음 가능 시각에서 7일 전이에요", () => {
    const { repair } = repairFromDetail(
      body({
        status: "UNDECIDED",
        payments: [
          // 보충해서 응답이 확인 전으로 돌아가도 도장은 남아요
          payment({
            stamped: true,
            nextRerequestAt: "2026-12-09T06:05:00Z",
          }),
          payment({ id: "pay2", stamped: false, nextRerequestAt: null }),
        ],
        availableActions: ["payments"],
      }),
    )
    const [a, b] = repair.payments!
    expect(a.stamped).toBe(true)
    expect(a.reaskedAt).toBe("2026-12-02T06:05:00.000Z")
    expect(b.stamped).toBe(false)
    expect(b.reaskedAt).toBeUndefined()
  })

  test("지불의 보류 사유·보충 버튼과 고친 내용을 수리 건 고친 내용과 같은 모양으로 옮겨요(#668)", () => {
    const fix = (patch: object) => ({
      newPartName: null,
      requestedBy: "TENANT" as const,
      reason: "영수증 다시 봤어요",
      answer: "PENDING" as const,
      answerReason: null,
      answeredAt: null,
      closedReason: null,
      createdAt: "2026-11-27T01:00:00Z",
      photos: [],
      availableActions: [],
      ...patch,
    })
    const { repair } = repairFromDetail(
      body({
        status: "UNDECIDED",
        confirmedTotal: 0,
        payments: [
          payment({
            response: "NEED_MORE",
            responseReason: "영수증이 흐려요",
            respondedAt: "2026-11-26T16:00:00Z",
            availableActions: ["supplement", "corrections", "accept-all"],
            corrections: [
              fix({
                id: "f1",
                field: "amount",
                newValue: 45000,
                status: "ACCEPTED",
                answer: "ACK",
                answeredAt: "2026-11-27T02:00:00Z",
              }),
              fix({
                id: "f2",
                field: "paidOn",
                newValue: "2026-11-25",
                status: "WAITING",
                availableActions: ["withdraw"],
              }),
            ],
          }),
        ],
        availableActions: ["payments"],
      }),
    )
    const [p] = repair.payments!
    // 화면에 버튼이 없는 행동(accept-all은 고친 내용 상자가 그려요)은 빼요
    expect(p.availableActions).toEqual(["supplement", "corrections"])
    // 한국 날짜로 보여요
    expect(p.disputes).toEqual([
      {
        by: "임대인",
        reason: "영수증이 흐려요",
        at: "2026-11-27",
        kind: "보류",
      },
    ])
    expect(p.corrections).toMatchObject([
      {
        id: "f1",
        field: "금액",
        from: "처음 확인한 모습",
        to: "45000",
        status: "반영",
        decidedBy: "임대인",
      },
      {
        id: "f2",
        field: "낸 날짜",
        from: "2026-11-26",
        to: "2026-11-25",
        status: "확인 대기",
        availableActions: ["withdraw"],
      },
    ])
  })

  test("지불 고친 내용의 근거 사진도 주소를 받아요", () => {
    const card = (id: string) => ({
      id,
      stage: "EVIDENCE",
      sortOrder: 0,
      uploadedBy: "TENANT" as const,
      hiddenOnLink: false,
      markedWrongAt: null,
      erased: null,
      createdAt: "2026-11-27T01:00:00Z",
      availableActions: [],
    })
    const ids = photoIdsOf(
      body({
        status: "UNDECIDED",
        payments: [
          payment({
            photos: [card("ph1")],
            corrections: [
              {
                id: "f1",
                field: "amount",
                newValue: 1,
                newPartName: null,
                requestedBy: "TENANT",
                reason: null,
                status: "WAITING",
                answer: "PENDING",
                answerReason: null,
                answeredAt: null,
                closedReason: null,
                createdAt: "2026-11-27T01:00:00Z",
                photos: [card("ph2")],
                availableActions: [],
              },
            ],
          }),
        ],
        availableActions: [],
      }),
    )
    expect(ids).toEqual(["ph1", "ph2"])
  })

  test("상대 안이 기다리면 지금 안 + 기다리는 안 ID와 동의·이견", () => {
    const { repair } = repairFromDetail(
      body({
        status: "PENDING",
        confirmedTotal: 50000,
        payments: [],
        agreed: null,
        waiting: {
          proposalId: "pr1",
          lines,
          noCost: false,
          proposedBySide: "TENANT",
          proposedAt: "2026-11-27T00:00:00Z",
          round: 1,
          availableActions: ["agree", "dispute"],
        },
        availableActions: ["payments"],
      }),
    )
    expect(repair.proposal).toMatchObject({
      by: "임차인",
      amount: 50000,
      payer: "나눠서",
      status: "합의 대기",
      round: 1,
      lines: [
        { side: "임차인", amount: 20000 },
        { side: "임대인", amount: 30000 },
      ],
    })
    expect(repair.changeProposal).toBeUndefined()
    expect(repair.moneyServer).toMatchObject({
      actions: ["payments"],
      proposalId: "pr1",
      proposalActions: ["agree", "dispute"],
      confirmedTotal: 50000,
    })
  })

  test("합의 뒤 바꾸자는 안: 지금 합의는 그대로, 기다리는 안은 바꾸자는 안", () => {
    const { repair } = repairFromDetail(
      body({
        status: "AGREED",
        confirmedTotal: 50000,
        payments: [],
        agreed: {
          proposalId: "pr0",
          lines: [{ kind: "LANDLORD", amount: 50000 }],
          noCost: false,
          proposedBySide: "LANDLORD",
          proposedAt: "2026-11-26T00:00:00Z",
        },
        waiting: {
          proposalId: "pr1",
          lines,
          noCost: false,
          proposedBySide: "LANDLORD",
          proposedAt: "2026-11-27T00:00:00Z",
          round: 2,
          availableActions: ["withdraw"],
        },
        availableActions: ["payments", "proposals"],
      }),
    )
    expect(repair.proposal).toMatchObject({
      payer: "임대인",
      status: "합의됨",
      amount: 50000,
    })
    expect(repair.changeProposal).toMatchObject({
      status: "합의 대기",
      round: 2,
    })
    expect(repair.moneyServer).toMatchObject({
      actions: ["payments", "proposals"],
      proposalId: "pr1",
      proposalActions: ["withdraw"],
    })
  })

  test("비용 없음 합의는 줄 없이 비용 없음", () => {
    const { repair } = repairFromDetail(
      body({
        status: "NO_COST",
        agreed: {
          proposalId: "pr0",
          noCost: true,
          proposedBySide: "TENANT",
          proposedAt: "2026-11-26T00:00:00Z",
        },
        availableActions: [],
      }),
    )
    expect(repair.proposal).toMatchObject({
      status: "비용 없음",
      amount: 0,
      lines: [],
    })
  })

  test("이견이면 마지막 안을 지금 안으로, 미정(거둠)이면 이전 제안으로만", () => {
    const last = {
      proposalId: "pr1",
      lines,
      noCost: false,
      proposedBySide: "TENANT" as const,
      proposedAt: "2026-11-27T00:00:00Z",
    }
    const disputed = repairFromDetail(
      body({ status: "DISPUTE", last, availableActions: ["proposals"] }),
    ).repair
    expect(disputed.proposal).toMatchObject({ status: "이견" })
    expect(disputed.moneyServer?.proposalId).toBeUndefined()

    const closed = repairFromDetail(
      body({ status: "UNDECIDED", last, availableActions: ["proposals"] }),
    ).repair
    expect(closed.proposal).toBeUndefined()
    expect(closed.proposalHistory).toMatchObject([
      { closed: true, amount: 50000 },
    ])
    expect(closed.proposalHistory?.[0].withdrawn).toBeUndefined()
  })

  test("지불 증빙 사진도 주소를 받아요", () => {
    const card = {
      id: "ph1",
      stage: "EVIDENCE",
      uploadedBy: "TENANT" as const,
      sortOrder: 0,
      createdAt: "2026-11-26T01:00:00Z",
      hiddenOnLink: false,
      markedWrongAt: null,
      erased: null,
      availableActions: [],
    }
    const b = body({
      status: "UNDECIDED",
      payments: [payment({ photos: [card] })],
      availableActions: [],
    })
    expect(photoIdsOf(b)).toContain("ph1")
    const urls = new Map([["ph1", "https://img/ph1"]])
    expect(repairFromDetail(b, urls).repair.payments![0].photos).toEqual([
      "https://img/ph1",
    ])
  })
})

describe("지불·부담 제안 본문은 06 4-6 모양이에요", () => {
  test("부담 제안: 줄 종류·제3자 설명, 0원 줄은 빼고 본 안 ID를 함께", () => {
    expect(
      proposalBody(
        [
          { side: "제3자", label: "윗집", amount: 10000 },
          { side: "임차인", amount: 0 },
          { side: "임대인", amount: 40000 },
        ],
        { seenProposalId: "pr1" },
      ),
    ).toEqual({
      lines: [
        { kind: "THIRD_PARTY", thirdPartyLabel: "윗집", amount: 10000 },
        { kind: "LANDLORD", thirdPartyLabel: null, amount: 40000 },
      ],
      noCost: false,
      seenProposalId: "pr1",
    })
  })

  test("줄이 없으면 비용 없음(noCost), 사유는 넣지 않아요", () => {
    expect(proposalBody([])).toEqual({ lines: [], noCost: true })
  })

  test("제안 본문: 이견 사유는 역제안일 때만 함께 보내요(06 4-6 proposals)", () => {
    expect(
      Object.keys(
        proposalBody([{ side: "임대인", amount: 1000 }], {
          seenProposalId: "p1",
        }),
      ).sort(),
    ).toEqual(["lines", "noCost", "seenProposalId"])
    expect(
      Object.keys(
        proposalBody([{ side: "임대인", amount: 1000 }], {
          seenProposalId: "p1",
          disputeReason: "사유",
        }),
      ).sort(),
    ).toEqual(["disputeReason", "lines", "noCost", "seenProposalId"])
  })

  test("지불: 받는 사람이 낸 사람의 상대면 COUNTERPART, 업체 이름은 보내지 않아요", () => {
    expect(paymentParties("임대인", "임차인")).toEqual({
      payer: { kind: "LANDLORD", label: null },
      payee: { kind: "COUNTERPART", label: null },
    })
    expect(paymentParties("임차인", "업체", undefined, "○○설비")).toEqual({
      payer: { kind: "TENANT", label: null },
      payee: { kind: "VENDOR", label: null },
    })
    expect(paymentParties("제3자", "제3자", "보험사", "관리사무소")).toEqual({
      payer: { kind: "THIRD_PARTY", label: "보험사" },
      payee: { kind: "THIRD_PARTY", label: "관리사무소" },
    })
  })

  test("서버로 나타낼 수 없는 조합과 빈 관계 설명은 오류 글자", () => {
    expect(paymentParties("제3자", "임차인", "윗집")).toEqual(
      expect.any(String),
    )
    expect(paymentParties("임차인", "임차인")).toEqual(expect.any(String))
    expect(paymentParties("제3자", "업체")).toEqual(expect.any(String))
  })
})
