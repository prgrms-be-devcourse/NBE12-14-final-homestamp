import { act, fireEvent, render, screen } from "@testing-library/react"
import { expect, test, vi } from "vitest"
import { type Repair, type Room } from "../src/data/demo"
import { createDemo } from "./support/demo"
import {
  PAY_PHOTO_REQUIRED,
  RepairPayments,
} from "../src/features/payment/repair-payments"

vi.mock("../src/lib/photos", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../src/lib/photos")>()),
  readPhotos: async (files: FileList | null) =>
    Array.from(files ?? []).map((f) => `data:image/jpeg;base64,${f.name}`),
}))

// 3차 QA(후보 5): 사진 없이 [기록 남기기]를 누른 뒤 사진을 고르면 "증빙 사진 1장 이상" 오류가 사라져요.
// 다른 오류는 그대로 두고, 사진을 모두 빼면 다시 보여요
test("지불 기록: 증빙 사진 오류는 사진을 고르면 사라지고, 모두 빼면 다시 보인다", async () => {
  const demo = createDemo()
  const r: Repair = { ...structuredClone(demo.repairs[0]), payments: [] }
  const room = demo.rooms.find((x) => x.id === r.roomId) as Room
  render(
    <RepairPayments
      r={r}
      room={room}
      role="임차인"
      readOnly={false}
      actionsOf={() => []}
      onAction={() => {}}
    />,
  )
  fireEvent.click(screen.getAllByRole("button", { name: /지불 기록/ })[0])
  fireEvent.change(screen.getByLabelText("금액 (원)"), {
    target: { value: "50000" },
  })
  fireEvent.click(screen.getByRole("button", { name: "기록 남기기" }))
  expect((await screen.findByRole("alert")).textContent).toBe(
    PAY_PHOTO_REQUIRED,
  )

  const input = document.querySelector('input[type="file"]') as HTMLInputElement
  await act(async () => {
    fireEvent.change(input, {
      target: { files: [new File(["x"], "a.jpg", { type: "image/jpeg" })] },
    })
  })
  expect(screen.getByText(/1\/10장 선택됨/)).toBeTruthy()
  expect(screen.queryByText(PAY_PHOTO_REQUIRED)).toBeNull()

  fireEvent.click(screen.getByRole("button", { name: "첨부 사진 1 제외" }))
  expect(screen.getByText(PAY_PHOTO_REQUIRED)).toBeTruthy()
})
