import { render, screen } from "@testing-library/react"
import { describe, expect, test } from "vitest"
import type { Repair } from "../src/data/demo"
import { ApiProvider } from "../src/api"
import {
  repairFromDetail,
  type RepairCaseDetailBody,
} from "../src/api/http-repair-view"
import { RepairDetailPage } from "../src/pages/repair-detail-page"
import { RepairsPage } from "../src/pages/repairs-page"
import { createDemo } from "./support/demo"
import { fakeApi } from "./support/fake-server"

// 공유를 그만둔 뒤 보이는 범위는 그만둔 시각 기준이고 "○월 ○일 기준"을 함께 보여요(03 6-6 9번, 06 CONS-3e).
// 수리 목록과 상세는 같은 문장이에요. 날짜는 서버가 준 asOf로만 만들어요
const SENTENCE =
  "12월 4일 기준 기록이에요. 공유를 그만둔 뒤 상대가 남긴 것은 보이지 않아요."
const AS_OF = "2026-12-04T02:00:00Z"

const detailBody = (asOf: string | null): RepairCaseDetailBody => ({
  id: "c1",
  roomRecordId: "r1",
  mySide: "TENANT",
  registeredBy: "TENANT",
  status: "IN_PROGRESS",
  closeRequestedBy: null,
  closedBy: null,
  closeObjection: null,
  solo: false,
  createdAt: "2026-11-25T16:30:00Z",
  asOf,
  content: {
    no: 1,
    roomPartId: "p1",
    partName: "세면대",
    title: "수전에서 물이 새요",
    description: null,
  },
  defect: { ack: "ACK", nextRerequestAt: null },
  money: { status: "AGREED" },
  photos: [],
  causeNotes: [],
  progressNotes: [],
  availableActions: [],
})

describe("수리 상세 서버 값의 기준 시각", () => {
  test("상세 응답의 asOf를 화면 모델에 담는다", () => {
    expect(repairFromDetail(detailBody(AS_OF)).repair.asOf).toBe(AS_OF)
  })
  test("asOf가 없으면 기준도 없다", () => {
    expect(repairFromDetail(detailBody(null)).repair.asOf).toBeUndefined()
  })
})

describe("공유를 그만둔 뒤 수리 상세의 기준 날짜", () => {
  const show = (patch: Partial<Repair>) => {
    const db = createDemo()
    const base =
      db.repairs.find((x) => x.roomId === db.rooms[0].id) ?? db.repairs[0]
    const r: Repair = { ...structuredClone(base), ...patch }
    const room = db.rooms.find((x) => x.id === r.roomId) ?? db.rooms[0]
    render(
      <ApiProvider api={fakeApi()} accountId="dev-tenant">
        <RepairDetailPage
          r={r}
          onNotify={() => {}}
          room={room}
          role="임차인"
          db={db}
          isGuest={false}
          readOnly={false}
          onBack={() => {}}
          onAction={() => {}}
          onOpenModal={() => {}}
          onRecur={() => {}}
          onOpenRepair={() => {}}
          onCopyShareLink={() => {}}
          canAddRepair={false}
          partPhotos={[]}
          inspections={[]}
          renderPartPhoto={() => null}
          itemMasks={() => []}
          onPrefillUsed={() => {}}
        />
      </ApiProvider>,
    )
  }

  test("기준 시각이 있으면 목록과 같은 문장으로 기준 날짜를 보인다", () => {
    show({ asOf: AS_OF })
    expect(screen.getByText(SENTENCE)).toBeTruthy()
  })

  test("공유 중인 수리 상세에는 기준 안내가 없다", () => {
    show({ asOf: undefined })
    expect(screen.queryByText(/기준 기록이에요/)).toBeNull()
  })
})

describe("공유를 그만둔 뒤 수리 목록의 기준 날짜", () => {
  const list = (asOf: string | null) =>
    render(
      <RepairsPage
        role="임차인"
        repairs={[]}
        events={[]}
        asOf={asOf}
        moneyLeft={[]}
        filter="전체"
        setFilter={() => {}}
        search=""
        setSearch={() => {}}
        tabCount={() => 0}
        detail={() => {}}
      />,
    )

  test("기준 시각이 있으면 기준 날짜 문장을 보인다", () => {
    list(AS_OF)
    expect(screen.getByText(SENTENCE)).toBeTruthy()
  })

  test("기준 시각이 없으면 문장이 없다", () => {
    list(null)
    expect(screen.queryByText(/기준 기록이에요/)).toBeNull()
  })
})
