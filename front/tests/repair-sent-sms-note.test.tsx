import { fireEvent, render, screen } from "@testing-library/react"
import { describe, expect, test } from "vitest"
import type { Ack, Repair } from "../src/data/demo"
import { ApiProvider } from "../src/api"
import { RepairDetailPage } from "../src/pages/repair-detail-page"
import { createDemo } from "./support/demo"
import { fakeApi } from "./support/fake-server"

// 수리 상세 [진행·이력]의 "상대에게 보낸 문자" 칸(#950 리뷰). 상대가 이미 답했으면 기다린다고 하지 않아요
describe("상대에게 보낸 문자 칸", () => {
  const show = async (ack: Ack) => {
    const db = createDemo()
    const base =
      db.repairs.find((x) => x.roomId === db.rooms[0].id) ?? db.repairs[0]
    const r: Repair = {
      ...structuredClone(base),
      ack,
      notifyLog: [{ label: "보냈어요", at: "12/04 10:00" }],
      linkViews: 1,
    }
    // 목업 수리 건은 db에서 다시 읽어요. 바꾼 값을 db에도 넣어요
    db.repairs = db.repairs.map((x) => (x.id === r.id ? r : x))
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
          initialTab="progress"
        />
      </ApiProvider>,
    )
    // 이 칸은 [진행·이력]의 변경 이력 안에 있어요
    return screen
      .findByRole("button", { name: /변경 이력/ })
      .then((b) => fireEvent.click(b))
  }

  test("칸이 그려진다(대조)", async () => {
    await show("확인됨")
    expect(screen.getByText("상대에게 보낸 문자")).toBeTruthy()
    expect(screen.getByText("● 상대가 확인했어요")).toBeTruthy()
  })

  test("확인을 기다리면 기다리는 중이고 읽음 보장이 아니라고 알린다", async () => {
    await show("확인 대기")
    expect(screen.getByText("○ 상대 확인 기다리는 중")).toBeTruthy()
    expect(screen.getByText(/읽었는지는 알 수 없어요/)).toBeTruthy()
  })

  test.each(["보충 요청", "이견"] as const)(
    "상대가 %s으로 답했으면 기다리는 중이라고 하지 않는다",
    async (ack) => {
      await show(ack)
      expect(screen.queryByText("○ 상대 확인 기다리는 중")).toBeNull()
    },
  )
})
