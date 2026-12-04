import { describe, expect, test } from "vitest"
import type {
  ReadmeReport,
  RecordFileBody,
  RecordPhotoBody,
} from "../src/api/downloads"
import { buildReadmeHtml } from "../src/lib/room-readme"

// 읽어보기.html(DL-2): 기록.json과 같은 record로 만든, 인터넷 없이 열리는 사람용 사본
const photo = (id: string, patch: Partial<RecordPhotoBody> = {}) => ({
  photoId: id,
  file: `사진/${id}.jpg`,
  sha256: `${id}-sha`,
  uploadedBy: "TENANT" as const,
  target: { kind: "REPAIR_CASE", id: "c1" },
  createdAt: "2026-11-26T00:00:00Z",
  erased: null,
  ...patch,
})
const record = (patch: Partial<RecordFileBody> = {}): RecordFileBody => ({
  format: "homestamp-record/1",
  exportedAt: "2026-11-27T01:00:00Z",
  notice: "서비스에 남긴 기록의 사본이에요",
  mySide: "TENANT",
  roomStatus: "LIVING",
  actions: [
    {
      id: "a1",
      at: "2026-11-26T00:00:00Z",
      type: "REGISTER",
      side: "TENANT",
      target: { kind: "REPAIR_CASE", id: "c1234567-aaaa" },
      reason: "물이 새요",
      payload: { title: "욕실 누수" },
      photos: ["p1", "p2", "p3", "p4", "p5"].map((id) => ({
        photoId: id,
        sha256: `${id}-sha`,
        file: id === "p2" ? null : `사진/${id}.jpg`,
      })),
    },
  ],
  photos: [
    photo("p1"),
    photo("p2", {
      file: null,
      erased: { side: "TENANT", at: "2026-11-26T03:00:00Z", reason: "PRIVACY" },
    }),
    photo("p3"),
    photo("p4"),
    photo("p5"),
  ],
  pendingCorrections: [],
  ...patch,
})
const empty = { erased: [], missing: [], mismatched: [] }

describe("읽어보기.html 만들기(DL-2)", () => {
  test("보고서 내용이 없으면 안내와 함께 전체 기록과 ZIP 안의 사진을 보여 준다(DL-2a)", () => {
    const html = buildReadmeHtml(record(), empty, "302호")
    expect(html).toContain("<title>302호 · 우리 집 기록</title>")
    expect(html).toContain("제목·설명·금액을 받지 못해")
    expect(html).toContain("하자 등록")
    expect(html).toContain("세입자(나)")
    expect(html).toContain("물이 새요")
    expect(html).toContain(
      `src="${encodeURIComponent("사진")}/${encodeURIComponent("p1.jpg")}"`,
    )
    // 지문값은 기록.json에만 두고 보이지 않아요. ID 조각도 보이지 않아요
    expect(html).not.toContain("p1-sha")
    expect(html).not.toContain("c1234567")
    // 인터넷 없이 열려야 해서 http(s) 주소를 하나도 쓰지 않아요
    expect(html).not.toMatch(/https?:\/\//)
    expect(html).toContain("window.print()")
    expect(html).toContain("@media print")
  })

  test("지운 사진·받는 도중 지워진 사진·받지 못한 사진·지문값이 다른 사진을 그 자리에 표시한다", () => {
    const html = buildReadmeHtml(record(), {
      erased: ["p3"],
      missing: ["p4"],
      mismatched: ["p5"],
    })
    // 회원 화면·링크 화면과 같은 흔적 문구: 지운 측 · 시각(03 불변식 16)
    expect(html).toContain(
      "개인정보 때문에 지운 사진 · 세입자 · 2026. 11. 26. 12:00 (한국 시각)",
    )
    expect(html).toContain("받는 도중 지워진 사진")
    expect(html).toContain("받지 못한 사진")
    expect(html).toContain("받은 사진이 기록과 달라요")
    expect(html).not.toContain(`${encodeURIComponent("p3.jpg")}"`)
    expect(html).not.toContain(`${encodeURIComponent("p4.jpg")}"`)
  })

  test("운영이 다른 사람의 요청으로 지운 사진은 측 없이 사유·시각으로 표시한다(#691)", () => {
    const html = buildReadmeHtml(
      record({
        photos: [
          photo("p1"),
          photo("p2", {
            file: null,
            erased: {
              side: null,
              at: "2026-11-26T03:00:00Z",
              reason: "THIRD_PARTY",
            },
          }),
          photo("p3"),
          photo("p4"),
          photo("p5"),
        ],
      }),
      empty,
    )
    // view-urls·링크 화면과 같은 문구(erasedPhotoParts)
    expect(html).toContain(
      "다른 사람의 요청으로 지운 사진 · 2026. 11. 26. 12:00 (한국 시각)",
    )
    expect(html).not.toContain("개인정보 때문에 지운 사진")
  })

  test("확인 전 고친 내용은 따로 묶어 상태와 함께 보여 준다", () => {
    const html = buildReadmeHtml(
      record({
        pendingCorrections: [
          {
            id: "k1",
            target: { kind: "REPAIR_CASE", id: "c1234567-aaaa" },
            field: "title",
            newValue: "욕실 천장 누수",
            requestedBy: "LANDLORD",
            reason: "위치를 바로잡아요",
            createdAt: "2026-11-26T05:00:00Z",
            status: "REJECTED",
            answer: "DISPUTE",
            answerReason: "벽이에요",
            answeredAt: "2026-11-26T06:00:00Z",
          },
        ],
      }),
      empty,
    )
    expect(html).toContain("확인 전 고친 내용 1건")
    expect(html).toContain("욕실 천장 누수")
    expect(html).toContain("제목")
    expect(html).toContain("동의하지 않음")
    expect(html).toContain("사실과 달라요")
    expect(html).toContain("벽이에요")
  })

  test("기록에 든 글은 이스케이프해 스크립트가 돌지 않는다", () => {
    const html = buildReadmeHtml(
      record({
        actions: [
          {
            ...record().actions[0],
            reason: '<script>alert("x")</script>',
            photos: [],
          },
        ],
      }),
      empty,
      "<b>방</b>",
    )
    expect(html).not.toContain("<script>")
    expect(html).toContain("&lt;script&gt;")
    expect(html).toContain("&lt;b&gt;방&lt;/b&gt;")
  })

  test("기록이 없으면 빈 안내를 보여 주고 고친 내용 칸은 두지 않는다", () => {
    const html = buildReadmeHtml(record({ actions: [], photos: [] }), empty)
    expect(html).toContain("전체 기록 0건")
    expect(html).toContain("남긴 기록이 없어요.")
    expect(html).not.toContain("확인 전 고친 내용")
  })

  test("보고서 내용이 있으면 표지·점검·수리 건·정산을 사람 말로 묶어 보여 준다", () => {
    const card = (id: string, stage = "BEFORE") => ({
      id,
      stage,
      uploadedBy: "TENANT",
      sortOrder: 0,
      createdAt: "2026-11-26T00:00:00Z",
      hiddenOnLink: false,
      markedWrongAt: null,
      erased: null,
      availableActions: [],
    })
    const report = {
      room: {
        alias: "함께 쓰는 101호",
        region: {
          code: "1",
          sido: "서울특별시",
          sigungu: "종로구",
          dong: "청운동",
        },
        moveInDate: "2026-11-01",
      },
      repairs: [
        {
          id: "c1234567-aaaa",
          registeredBy: "TENANT",
          status: "IN_PROGRESS",
          closeObjection: null,
          createdAt: "2026-11-26T00:00:00Z",
          content: {
            no: 1,
            roomPartId: "rp",
            partName: "욕실",
            title: "욕실 누수",
            description: "천장에서 물이 떨어져요",
          },
          defect: { ack: "ACK", nextRerequestAt: null },
          money: {
            status: "AGREED",
            confirmedTotal: 80000,
            payments: [
              {
                id: "pay1",
                payer: { kind: "LANDLORD" },
                payee: { kind: "VENDOR" },
                amount: 80000,
                paidOn: "2026-11-27",
                response: "ACK",
              },
            ],
            agreed: {
              proposalId: "pr1",
              lines: [{ kind: "LANDLORD", amount: 80000 }],
              proposedBySide: "LANDLORD",
              proposedAt: "2026-11-27T00:00:00Z",
            },
          },
          photos: [card("p1")],
          causeNotes: [],
          progressNotes: [
            {
              id: "n1",
              side: "LANDLORD",
              text: "업체가 금요일에 와요",
              createdAt: "2026-11-26T02:00:00Z",
            },
          ],
        },
      ],
      inspections: [
        {
          id: "i1",
          kind: "MOVE_IN",
          status: "LOCKED",
          authorSide: "TENANT",
          createdAt: "2026-11-01T00:00:00Z",
          items: [
            {
              id: "it1",
              status: "ACK",
              addedBy: "TENANT",
              addedAfterLock: false,
              addedAfterEnd: false,
              version: {
                no: 1,
                roomPartId: "rp2",
                partName: "거실 벽",
                description: "못 자국 3개",
              },
              photos: [card("p3", "MOVE_IN")],
            },
          ],
        },
      ],
      settlement: {
        createdAt: "2026-12-01T00:00:00Z",
        finishRequestedBy: null,
        deposit: { agreedAmount: 10000000, waiting: null },
        items: [
          {
            id: "s1",
            source: "REPAIR",
            repairCaseId: "c1234567-aaaa",
            category: null,
            status: "AGREED",
            agreed: { direction: "DEDUCT", amount: 30000, reason: null },
            waiting: null,
            last: null,
          },
        ],
        sheet: { calculatedAmount: 9970000 },
        transfers: [],
      },
    } as unknown as ReadmeReport
    const html = buildReadmeHtml(
      record({
        actions: [
          ...record().actions,
          {
            id: "a2",
            at: "2026-11-26T02:00:00Z",
            type: "NOTE_PROGRESS",
            side: "LANDLORD",
            target: { kind: "REPAIR_CASE", id: "c1234567-aaaa" },
            reason: null,
            payload: {},
            photos: [],
          },
        ],
      }),
      empty,
      undefined,
      report,
    )
    // 표지
    expect(html).toContain("<title>함께 쓰는 101호 · 우리 집 기록</title>")
    expect(html).toContain("서울특별시 종로구 청운동")
    expect(html).toContain("2026. 11. 01.")
    // 입주 점검
    expect(html).toContain("입주 점검")
    expect(html).toContain("거실 벽")
    expect(html).toContain("못 자국 3개")
    // 수리 건: 제목·부위·설명·상태·지불·나눈 금액·지난 일의 남긴 글
    expect(html).toContain("욕실 누수")
    expect(html).toContain("천장에서 물이 떨어져요")
    expect(html).toContain("고치는 중")
    expect(html).toContain("수리비 합의")
    expect(html).toContain("집주인 → 업체")
    expect(html).toContain("집주인 80,000원")
    expect(html).toContain("업체가 금요일에 와요")
    // 정산: 수리 건 항목은 수리 건 제목으로
    expect(html).toContain("10,000,000원")
    expect(html).toContain("욕실 누수 <b>-30,000원</b>")
    expect(html).toContain("9,970,000원")
    // 보고서가 있으면 안내 문구와 부록 펼침은 없어요
    expect(html).not.toContain("제목·설명·금액을 받지 못해")
    expect(html).not.toContain('class="appendix" open')
  })
})
