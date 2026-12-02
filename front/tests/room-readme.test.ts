import { describe, expect, test } from "vitest"
import type { RecordFileBody, RecordPhotoBody } from "../src/api/downloads"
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
  test("외부 주소 없이 행동 기록과 ZIP 안의 사진 경로를 보여 준다(DL-2a)", () => {
    const html = buildReadmeHtml(record(), empty, "302호")
    expect(html).toContain("<title>홈스탬프 기록 사본 · 302호</title>")
    expect(html).toContain("하자 등록")
    expect(html).toContain("임차인")
    expect(html).toContain("수리 건 · c1234567")
    expect(html).toContain("사유: 물이 새요")
    expect(html).toContain("욕실 누수")
    expect(html).toContain(
      `src="${encodeURIComponent("사진")}/${encodeURIComponent("p1.jpg")}"`,
    )
    expect(html).toContain("p1-sha")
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
    expect(html).toContain("받은 사진의 지문값이 기록과 달라요")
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
    expect(html).toContain("동의하지 않음 · 이견")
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

  test("행동이 없으면 빈 안내를 보여 주고 고친 내용 칸은 두지 않는다", () => {
    const html = buildReadmeHtml(record({ actions: [], photos: [] }), empty)
    expect(html).toContain("행동 기록 0건")
    expect(html).toContain("남긴 행동이 없어요.")
    expect(html).not.toContain("확인 전 고친 내용")
  })
})
