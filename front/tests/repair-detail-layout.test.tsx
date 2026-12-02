import { fireEvent, render, screen } from "@testing-library/react"
import { expect, test } from "vitest"
import { RepairDetail } from "@/features/repair/repair-detail"
import { createDemo } from "./support/demo"

test("하자 상세는 내 차례에서 수리비로 이동하고 변경 이력은 진행 탭에서 펼친다", () => {
  const { repairs, rooms } = createDemo()
  render(
    <RepairDetail
      r={{
        ...repairs[0],
        waiting: [{ by: "임차인", kind: "비용 제안 응답", unconfirmed: false }],
      }}
      room={rooms[0]}
      role="임차인"
      events={[]}
      onBack={() => {}}
      backLabel="수리 기록"
      gallery={null}
      description={<p>하자 설명</p>}
      corrections={null}
      payments={<h3>지불 기록</h3>}
      money={<h3>비용 나누기</h3>}
      progress={<p>진행 내용</p>}
      causes={<p>원인 설명</p>}
      timeline={<p>완료 요청이 기록됐어요</p>}
    />,
  )
  expect(screen.getAllByRole("tab")).toHaveLength(3)
  expect(screen.queryByText("완료 요청이 기록됐어요")).toBeNull()
  fireEvent.click(
    screen.getByRole("button", { name: /내 차례.*비용 제안 응답/ }),
  )
  expect(
    screen.getByRole("tab", { name: "수리비", selected: true }),
  ).toBeTruthy()
  expect(screen.getByRole("heading", { name: "지불 기록" })).toBeTruthy()
  expect(screen.getByRole("heading", { name: "비용 나누기" })).toBeTruthy()
  fireEvent.click(screen.getByRole("tab", { name: "진행·이력" }))
  expect(screen.getByText("진행 내용")).toBeTruthy()
  expect(screen.getByText("원인 설명")).toBeTruthy()
  expect(screen.queryByText("완료 요청이 기록됐어요")).toBeNull()
  fireEvent.click(screen.getByRole("button", { name: /변경 이력/ }))
  expect(screen.getByText("완료 요청이 기록됐어요")).toBeTruthy()
})
