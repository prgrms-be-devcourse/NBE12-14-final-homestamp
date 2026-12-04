import { render, screen } from "@testing-library/react"
import { describe, expect, test } from "vitest"
import type { Repair } from "../src/data/demo"
import { ApiProvider } from "../src/api"
import { RepairDetailPage } from "../src/pages/repair-detail-page"
import { createDemo } from "./support/demo"
import { fakeApi } from "./support/fake-server"

// #922 리뷰: 사진 장 수는 그 사람이 실제로 보는 장 수예요. 링크 손님에게 전체 장 수를 보이면 숨긴 사진이 몇 장인지 드러나요
describe("수리 상세의 사진 장 수", () => {
  const show = (patch: Partial<Repair>, isGuest: boolean) => {
    const db = createDemo()
    const base =
      db.repairs.find((x) => x.roomId === db.rooms[0].id) ?? db.repairs[0]
    const r: Repair = {
      ...structuredClone(base),
      photos: ["b0.jpg", "b1.jpg", "b2.jpg"],
      wrongPhotos: [],
      afterPhotos: ["a0.jpg", "a1.jpg"],
      afterRecords: [
        {
          id: "ar1",
          title: "수리 후",
          at: "2026-12-01",
          by: base.author,
          description: "",
          photos: ["a0.jpg", "a1.jpg"],
        },
      ] as Repair["afterRecords"],
      serverPhotos: undefined,
      hidden: false,
      hiddenPhotos: [],
      ...patch,
    }
    const room = db.rooms.find((x) => x.id === r.roomId) ?? db.rooms[0]
    render(
      <ApiProvider api={fakeApi()} accountId={isGuest ? "" : "dev-tenant"}>
        <RepairDetailPage
          r={r}
          onNotify={() => {}}
          room={room}
          role="임차인"
          db={db}
          isGuest={isGuest}
          readOnly={isGuest}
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
    const heading = (name: string) =>
      screen
        .getAllByRole("heading", { level: 3 })
        .find((h) => h.textContent?.startsWith(name))?.textContent
    return { before: heading("수리 전 사진"), after: heading("수리 후 사진") }
  }

  test("회원은 전체 장 수를 봐요", () => {
    expect(show({ hiddenPhotos: ["b:0", "a:ar1:1"] }, false)).toEqual({
      before: "수리 전 사진3장",
      after: "수리 후 사진2장",
    })
  })

  test("링크 손님은 숨긴 사진을 뺀 장 수만 봐요", () => {
    expect(show({ hiddenPhotos: ["b:0", "a:ar1:1"] }, true)).toEqual({
      before: "수리 전 사진2장",
      after: "수리 후 사진1장",
    })
  })

  test("기록 전체를 숨겼으면 손님에게 장 수를 보이지 않아요", () => {
    expect(show({ hidden: true }, true).before).toBe("수리 전 사진")
  })
})
