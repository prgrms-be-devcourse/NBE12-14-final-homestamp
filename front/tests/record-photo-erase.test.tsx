import { fireEvent, render, screen, within } from "@testing-library/react"
import { describe, expect, test, vi } from "vitest"
import { endpoints } from "../src/api/endpoints"
import {
  repairFromDetail,
  type RepairCaseDetailBody,
  type ServerCorrection,
  type ServerPayment,
} from "../src/api/http-repair-view"
import type { ServerPhotoCard } from "../src/api/http-photo-view"
import { photoIdIn, post, type RecordRequest } from "../src/api/records"
import { PhotoVisibility } from "../src/features/repair/repair-records"
import { hasErasablePhoto } from "../src/features/repair/record-photos"

// 수리 전·후 밖의 기록 사진(원인 설명·진행 상황·고친 내용·지불·지불의 고친 내용)도 개인정보 때문에 지울 수 있어요(06 PHO-5, #970).
// 권한은 서버가 준 사진 행동(availableActions)만 따르고, 지우기 말고 링크 숨김·잘못 올림 표시는 더하지 않아요.
const card = (patch: Partial<ServerPhotoCard>): ServerPhotoCard => ({
  id: "p1",
  stage: "PROGRESS",
  uploadedBy: "TENANT",
  sortOrder: 0,
  createdAt: "2026-12-03T01:00:00Z",
  hiddenOnLink: false,
  markedWrongAt: null,
  erased: null,
  availableActions: [],
  ...patch,
})
const correction = (
  id: string,
  photos: ServerPhotoCard[],
  field = "description",
): ServerCorrection => ({
  id,
  field,
  newValue: "새 값",
  newPartName: null,
  requestedBy: "TENANT",
  reason: "다시 적어요",
  status: "WAITING",
  answer: "PENDING",
  answerReason: null,
  answeredAt: null,
  closedReason: null,
  createdAt: "2026-12-03T02:00:00Z",
  photos,
  availableActions: [],
})
const payment = (patch: Partial<ServerPayment>): ServerPayment => ({
  id: "pay-1",
  payer: { kind: "TENANT" },
  payee: { kind: "VENDOR" },
  amount: 30000,
  paidOn: "2026-12-03",
  recordedBySide: "TENANT",
  versionNo: 1,
  response: "PENDING",
  createdAt: "2026-12-03T03:00:00Z",
  ...patch,
})
const note = (photos: ServerPhotoCard[], side: "TENANT" | "LANDLORD") => ({
  id: `n-${side}`,
  side,
  text: side === "TENANT" ? "업체에 연락했어요" : "부품을 주문했어요",
  asksCheck: false,
  createdAt: "2026-12-03T01:00:00Z",
  photos,
  response: null,
  canRespond: false,
})
const body = (
  patch: Partial<RepairCaseDetailBody> = {},
): RepairCaseDetailBody => ({
  id: "c1",
  roomRecordId: "r1",
  mySide: "TENANT",
  registeredBy: "TENANT",
  status: "IN_PROGRESS",
  closeRequestedBy: null,
  closedBy: null,
  closeObjection: null,
  solo: false,
  createdAt: "2026-12-01T01:00:00Z",
  asOf: null,
  content: {
    no: 1,
    roomPartId: "part-1",
    partName: "세면대",
    title: "수전에서 물이 새요",
    description: null,
  },
  defect: { ack: "ACK", nextRerequestAt: null },
  money: { status: "UNDECIDED" },
  photos: [],
  causeNotes: [],
  progressNotes: [],
  availableActions: [],
  ...patch,
})
const ERASE_ALL = ["hide-on-link", "mark-wrong", "erase"]
// 내 진행 상황 사진 1장(지우기 가능) + 상대 진행 상황 사진 1장
const progressBody = (mine: Partial<ServerPhotoCard> = {}) =>
  body({
    progressNotes: [
      note(
        [card({ id: "pg-mine", availableActions: ERASE_ALL, ...mine })],
        "TENANT",
      ),
      note(
        [
          card({
            id: "pg-other",
            uploadedBy: "LANDLORD",
            availableActions: [],
          }),
        ],
        "LANDLORD",
      ),
    ],
  })

describe("기록 사진을 서버 사진 ID·행동과 연결해요", () => {
  test("원인 설명(고치기 전 설명 포함)·진행 상황·고친 내용·지불·지불 고친 내용의 내 사진에 지우기를 둬요", () => {
    const mine = (id: string) => card({ id, availableActions: ["erase"] })
    const { repair } = repairFromDetail(
      body({
        causeNotes: [
          {
            id: "cause-2",
            side: "TENANT",
            text: "배관이 낡았어요",
            basis: "SEEN",
            expertName: null,
            previousId: "cause-1",
            createdAt: "2026-12-02T01:00:00Z",
            response: null,
            photos: [mine("ph-cause-2")],
            canRespond: false,
            previous: [
              {
                id: "cause-1",
                side: "TENANT",
                text: "잘 모르겠어요",
                basis: "GUESS",
                expertName: null,
                previousId: null,
                createdAt: "2026-12-01T01:00:00Z",
                response: null,
                photos: [mine("ph-cause-1")],
                canRespond: false,
                previous: [],
              },
            ],
          },
        ],
        progressNotes: [note([mine("ph-progress")], "TENANT")],
        corrections: [correction("fix-1", [mine("ph-fix")])],
        money: {
          status: "UNDECIDED",
          payments: [
            payment({
              photos: [mine("ph-pay")],
              corrections: [
                correction("pfix-1", [mine("ph-pay-fix")], "amount"),
              ],
            }),
          ],
        },
      }),
    )
    const record = Object.entries(repair.serverPhotos ?? {}).filter(([k]) =>
      k.startsWith("r:"),
    )
    expect(Object.fromEntries(record.map(([k, v]) => [k, v.id]))).toEqual({
      "r:cause:cause-2:0": "ph-cause-2",
      "r:cause:cause-1:0": "ph-cause-1",
      "r:progress:n-TENANT:0": "ph-progress",
      "r:correction:fix-1:0": "ph-fix",
      "r:payment:pay-1:0": "ph-pay",
      "r:payment-correction:pfix-1:0": "ph-pay-fix",
    })
    for (const [, v] of record) {
      expect(v.mine).toBe(true)
      expect(v.availableActions).toEqual(["erase"])
    }
    expect(repair.serverPhotos?.["r:progress:n-TENANT:0"]).toMatchObject({
      label: "진행 상황 사진 1",
      note: "12월 3일 · 업체에 연락했어요",
    })
    expect(hasErasablePhoto(repair)).toBe(true)
    expect(photoIdIn(repair, "r:payment:pay-1:0")).toBe("ph-pay")
  })

  test("상대 사진은 내 사진이 아니고, 지운 사진은 넣지 않아요(순번은 지운 사진을 건너뛰지 않아요)", () => {
    const { repair } = repairFromDetail(
      body({
        progressNotes: [
          note(
            [
              card({
                id: "gone",
                erased: {
                  side: "TENANT",
                  at: "2026-12-03T05:00:00Z",
                  reason: "PRIVACY",
                },
              }),
              card({
                id: "kept",
                sortOrder: 1,
                availableActions: ["erase"],
              }),
            ],
            "TENANT",
          ),
          note([card({ id: "theirs", uploadedBy: "LANDLORD" })], "LANDLORD"),
        ],
      }),
    )
    const s = repair.serverPhotos ?? {}
    expect(s["r:progress:n-TENANT:0"]).toBeUndefined()
    expect(s["r:progress:n-TENANT:1"]?.id).toBe("kept")
    expect(s["r:progress:n-LANDLORD:0"]?.mine).toBe(false)
    // 상대 사진만 있으면 사진 관리를 열 까닭이 없어요
    expect(
      hasErasablePhoto(
        repairFromDetail(
          body({
            progressNotes: [
              note(
                [
                  card({
                    id: "theirs",
                    uploadedBy: "LANDLORD",
                    availableActions: ["erase"],
                  }),
                ],
                "LANDLORD",
              ),
            ],
          }),
        ).repair,
      ),
    ).toBe(false)
  })
})

describe("내 사진 관리에서 기록 사진은 지우기만 해요", () => {
  const show = (b: RepairCaseDetailBody, readOnly = false) => {
    const onAction = vi.fn<(request: RecordRequest) => void>()
    const { repair } = repairFromDetail(b, new Map())
    render(
      <PhotoVisibility
        r={repair}
        role="임차인"
        onAction={onAction}
        readOnly={readOnly}
        open
      />,
    )
    return onAction
  }

  test("내 진행 상황 사진만 보이고, 상대 사진·링크 숨김·잘못 올림 표시는 없어요", () => {
    show(progressBody())
    expect(
      screen.getByRole("checkbox", {
        name: "진행 상황 사진 1 (12월 3일 10:00 · 업체에 연락했어요) 선택",
      }),
    ).toBeTruthy()
    expect(screen.getAllByRole("checkbox", { name: /진행 상황/ })).toHaveLength(
      1,
    )
    // 서버가 hide-on-link·mark-wrong을 줘도 기록 사진에는 그리지 않아요(#970 범위)
    expect(screen.queryByRole("button", { name: "링크에서 숨김" })).toBeNull()
    expect(
      screen.queryByRole("button", { name: "잘못 올린 사진 표시" }),
    ).toBeNull()
    expect(screen.getByRole("button", { name: "사진 지우기" })).toBeTruthy()
  })

  test("서버가 지우기를 주지 않은 내 기록 사진은 목록에 없어요", () => {
    show(progressBody({ availableActions: ["hide-on-link"] }))
    expect(screen.queryByRole("checkbox", { name: /진행 상황/ })).toBeNull()
    expect(screen.getByText("내가 올린 사진이 없어요.")).toBeTruthy()
  })

  test("확인 창을 거쳐 서버 사진 ID로 지워요", () => {
    const onAction = show(progressBody())
    fireEvent.click(
      screen.getByRole("checkbox", {
        name: "진행 상황 사진 1 (12월 3일 10:00 · 업체에 연락했어요) 선택",
      }),
    )
    fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
    expect(screen.getByText("이 사진을 지울까요?")).toBeTruthy()
    expect(onAction).not.toHaveBeenCalled()
    fireEvent.click(
      within(screen.getByRole("dialog")).getByRole("button", {
        name: "지우기",
      }),
    )
    expect(onAction.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("pg-mine", "erase")),
    ])
    expect(onAction.mock.calls[0][1]).toBe(
      "개인정보 사진 지우기 · 진행 상황 사진 1 (12월 3일 10:00 · 업체에 연락했어요)",
    )
  })

  test("읽기 전용 기록(정산 완료·합류 전)에서도 서버가 준 지우기는 보여요", () => {
    show(progressBody(), true)
    expect(
      screen.getByRole("checkbox", {
        name: "진행 상황 사진 1 (12월 3일 10:00 · 업체에 연락했어요) 선택",
      }),
    ).toBeTruthy()
  })

  test("공유를 그만둔 뒤(asOf)에도 서버가 지우기를 주면 지울 수 있어요", () => {
    const onAction = show({
      ...progressBody(),
      asOf: "2026-12-04T00:00:00Z",
    })
    fireEvent.click(screen.getByRole("checkbox", { name: "전체 선택" }))
    fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
    fireEvent.click(
      within(screen.getByRole("dialog")).getByRole("button", {
        name: "지우기",
      }),
    )
    expect(onAction.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("pg-mine", "erase")),
    ])
  })
})

describe("지운 뒤 다시 받은 상세", () => {
  test("진행 상황 기록은 그대로이고 사진 자리에 지운 흔적이 남으며, 사진 관리에서는 빠져요", () => {
    const { repair } = repairFromDetail(
      progressBody({
        erased: {
          side: "TENANT",
          at: "2026-12-04T03:00:00Z",
          reason: "PRIVACY",
        },
        availableActions: [],
      }),
    )
    const mineNote = repair.progressNotes?.find((n) => n.id === "n-TENANT")
    expect(mineNote?.text).toBe("업체에 연락했어요")
    expect(mineNote?.photos).toHaveLength(1)
    const svg = decodeURIComponent(mineNote!.photos[0])
    expect(svg).toContain("개인정보 때문에 지운 사진")
    expect(svg).toContain("세입자 · 12월 4일")
    // 상대 기록도 그대로예요
    expect(repair.progressNotes?.find((n) => n.id === "n-LANDLORD")?.text).toBe(
      "부품을 주문했어요",
    )
    expect(repair.serverPhotos?.["r:progress:n-TENANT:0"]).toBeUndefined()
    expect(hasErasablePhoto(repair)).toBe(false)
  })
})

// U1: 사진 이름은 기록 종류·작성 날짜(같은 날 여럿이면 시각)·첨부 순번으로 가르고, 상대 기록까지 센 번호는 쓰지 않아요
describe("기록 사진 이름으로 지울 사진을 가려요", () => {
  const twoSameDay = body({
    progressNotes: [
      note([card({ id: "a", availableActions: ["erase"] })], "TENANT"),
      {
        ...note([card({ id: "b", availableActions: ["erase"] })], "TENANT"),
        id: "n-T2",
        text: "업체가 오늘 와서 부품을 갈아 끼웠어요",
        createdAt: "2026-12-03T08:05:00Z",
      },
      note([card({ id: "c", uploadedBy: "LANDLORD" })], "LANDLORD"),
    ],
  })

  test("같은 날 같은 종류 기록이 여럿이면 시각을 적고, 기록 글 앞부분을 보조 줄에 둬요", () => {
    const s = repairFromDetail(twoSameDay).repair.serverPhotos ?? {}
    expect(s["r:progress:n-TENANT:0"]?.note).toBe(
      "12월 3일 10:00 · 업체에 연락했어요",
    )
    // 16자를 넘는 글은 줄여요
    expect(s["r:progress:n-T2:0"]?.note).toBe(
      "12월 3일 17:05 · 업체가 오늘 와서 부품을 갈아…",
    )
    expect(s["r:progress:n-T2:0"]?.label).toBe("진행 상황 사진 1")
  })

  test("상대 쪽에서 봐도 상대 기록 수로 번호가 붙지 않아요", () => {
    const { repair } = repairFromDetail({
      ...twoSameDay,
      mySide: "LANDLORD",
    })
    expect(repair.serverPhotos?.["r:progress:n-LANDLORD:0"]).toMatchObject({
      mine: true,
      label: "진행 상황 사진 1",
    })
  })

  test("화면에는 짧은 이름과 보조 줄이 보이고, 체크 칸·확인 창·지우기 요청은 고른 사진과 같아요", () => {
    const onAction = vi.fn<(request: RecordRequest) => void>()
    const { repair } = repairFromDetail(twoSameDay, new Map())
    render(
      <PhotoVisibility r={repair} role="임차인" onAction={onAction} open />,
    )
    expect(screen.getAllByText("진행 상황 사진 1")).toHaveLength(2)
    expect(
      screen.getByText("12월 3일 17:05 · 업체가 오늘 와서 부품을 갈아…"),
    ).toBeTruthy()
    fireEvent.click(
      screen.getByRole("checkbox", {
        name: "진행 상황 사진 1 (12월 3일 17:05 · 업체가 오늘 와서 부품을 갈아…) 선택",
      }),
    )
    fireEvent.click(screen.getByRole("button", { name: "사진 지우기" }))
    const dialog = screen.getByRole("dialog")
    expect(
      within(dialog).getByText(
        "진행 상황 사진 1 (12월 3일 17:05 · 업체가 오늘 와서 부품을 갈아…)",
      ),
    ).toBeTruthy()
    fireEvent.click(within(dialog).getByRole("button", { name: "지우기" }))
    expect(onAction.mock.calls[0][0]).toEqual([
      post(endpoints.photoAction("b", "erase")),
    ])
  })
})
