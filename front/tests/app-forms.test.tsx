import { expect, test, vi } from "vitest"
import { fireEvent, render, screen, within } from "@testing-library/react"
import App from "../src/App"
import { ZONE_PART_ERROR } from "../src/lib/record-commands"

vi.mock("../src/api/create-api", async () => {
  const f = await import("./support/fake-server")
  return { createApi: () => f.fakeApi(f.room302) }
})
vi.mock("../src/api/auth", async (importOriginal) => {
  const m = await importOriginal<typeof import("../src/api/auth")>()
  const fake = await import("./support/fake-auth")
  return { ...m, createAuth: fake.createLocalAuth }
})

// App에서 입력 창을 열고 닫는 흐름(창 부품은 features/*/…-form). 개발용 확인 계정·호실로 시작해요.
async function login() {
  render(<App />)
  fireEvent.change(await screen.findByLabelText("이메일"), {
    target: { value: "test@gmail.com" },
  })
  fireEvent.change(screen.getByLabelText("비밀번호"), {
    target: { value: "aaaa1111" },
  })
  fireEvent.click(screen.getByRole("button", { name: "로그인", exact: true }))
  await screen.findAllByText(/이 호실에서 세입자 쪽/)
}

test("하자 등록 창: 호실 상세에서 열고, 사진 없이 보내면 안내하고, 취소하면 닫힌다", async () => {
  await login()
  fireEvent.click(screen.getByRole("button", { name: /호실 상태 보기/ }))
  fireEvent.click(await screen.findByRole("button", { name: /하자 등록/ }))
  const dialog = await screen.findByRole("dialog")
  expect(within(dialog).getByText("새 하자 기록")).toBeTruthy()
  // 문맥 없이 열면 부위를 미리 골라 두지 않아요(UX-6). 고르지 않고 보내면 부위 칸 아래에서 막아요
  await expect
    .poll(
      () =>
        within(dialog).queryByRole("combobox", { name: "구역" })?.textContent,
    )
    .toMatch(/^구역 선택/)
  fireEvent.change(within(dialog).getByLabelText("기록 제목"), {
    target: { value: "천장 물 자국" },
  })
  fireEvent.change(within(dialog).getByLabelText(/^상태 설명/), {
    target: { value: "얼룩이 있어요" },
  })
  fireEvent.click(within(dialog).getByRole("button", { name: /기록 남기기/ }))
  expect(within(dialog).getByRole("alert").textContent).toBe(ZONE_PART_ERROR)
  for (const [name, option] of [
    ["구역", "욕실"],
    ["부위", "천장"],
  ]) {
    fireEvent.click(await within(dialog).findByRole("combobox", { name }))
    const o = await screen.findByRole("option", { name: option })
    o.focus()
    fireEvent.keyDown(o, { key: "Enter" })
  }
  await expect
    .poll(
      () =>
        within(dialog).queryByRole("combobox", { name: "부위" })?.textContent,
    )
    .toMatch(/^천장/)
  // 부위를 나중에 골라도 먼저 쓴 내용은 그대로예요
  expect(
    (within(dialog).getByLabelText("기록 제목") as HTMLInputElement).value,
  ).toBe("천장 물 자국")
  fireEvent.click(within(dialog).getByRole("button", { name: /기록 남기기/ }))
  expect(within(dialog).getByRole("alert").textContent).toBe(
    "수리 전 사진을 1장 이상 첨부해 주세요.",
  )
  fireEvent.click(within(dialog).getByRole("button", { name: "취소" }))
  await expect.poll(() => screen.queryByText("새 하자 기록")).toBeNull()
})

test("내 계정 창: 계정 정보를 보여 주고 로그아웃하면 로그인 화면으로 간다", async () => {
  await login()
  fireEvent.click(screen.getAllByRole("button", { name: /김냥냥 님/ })[0])
  const dialog = await screen.findByRole("dialog")
  expect(within(dialog).getByText("내 계정")).toBeTruthy()
  expect(within(dialog).getByText("test@gmail.com")).toBeTruthy()
  fireEvent.click(within(dialog).getByRole("button", { name: /로그아웃/ }))
  expect(
    await screen.findByRole("button", { name: "로그인", exact: true }),
  ).toBeTruthy()
})
