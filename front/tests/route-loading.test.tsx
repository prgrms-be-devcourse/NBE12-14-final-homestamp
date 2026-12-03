import { expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import App from "../src/App"

// F-4: 주소로 바로 연 호실 화면(새로고침)은 내 호실 목록을 받기 전에 '찾을 수 없음'을 띄우지 않고 불러오는 중으로 보여요.
// 받은 뒤에도 없는 호실이면 지금처럼 '찾을 수 없음'이에요
const gate = vi.hoisted(() => {
  let open: () => void = () => undefined
  const state = { wait: Promise.resolve() }
  return {
    state,
    hold() {
      state.wait = new Promise<void>((r) => (open = r))
    },
    release: () => open(),
  }
})
vi.mock("../src/api/create-api", async () => {
  const f = await import("./support/fake-server")
  return {
    createApi: () =>
      f.fakeApi(async (method, path, body) => {
        if (method === "GET" && path.split("?")[0] === "/api/rooms")
          await gate.state.wait
        return f.room302(method, path, body)
      }),
  }
})
vi.mock("../src/api/auth", async (importOriginal) => {
  const m = await importOriginal<typeof import("../src/api/auth")>()
  const fake = await import("./support/fake-auth")
  return { ...m, createAuth: fake.createLocalAuth }
})

async function loginAt(path: string) {
  window.history.replaceState(null, "", path)
  render(<App />)
  fireEvent.change(await screen.findByLabelText("이메일"), {
    target: { value: "test@gmail.com" },
  })
  fireEvent.change(screen.getByLabelText("비밀번호"), {
    target: { value: "aaaa1111" },
  })
  fireEvent.click(screen.getByRole("button", { name: "로그인", exact: true }))
}

test("호실 목록을 받기 전에는 '찾을 수 없음' 대신 불러오는 중이고, 받으면 그 호실 화면이에요", async () => {
  gate.hold()
  await loginAt("/rooms/302/money")
  await screen.findByText("기록을 불러오는 중이에요")
  expect(screen.queryByText("찾을 수 없는 기록이에요")).toBeNull()
  gate.release()
  await waitFor(() =>
    expect(screen.queryByText("기록을 불러오는 중이에요")).toBeNull(),
  )
  expect(screen.queryByText("찾을 수 없는 기록이에요")).toBeNull()
})

test("목록을 받은 뒤에도 없는 호실이면 '찾을 수 없음'이에요", async () => {
  gate.state.wait = Promise.resolve()
  await loginAt("/rooms/no-such-room/money")
  await screen.findByText("찾을 수 없는 기록이에요")
  expect(screen.queryByText("기록을 불러오는 중이에요")).toBeNull()
})
