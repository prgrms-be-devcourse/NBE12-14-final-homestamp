import { afterEach, expect, test, vi } from "vitest"
import { cleanup, render, screen } from "@testing-library/react"
import App from "../src/App"

vi.mock("../src/api/create-api", async () => {
  const f = await import("./support/fake-server")
  return { createApi: () => f.fakeApi(f.room302) }
})
vi.mock("../src/api/auth", async (importOriginal) => {
  const m = await importOriginal<typeof import("../src/api/auth")>()
  const fake = await import("./support/fake-auth")
  return { ...m, createAuth: fake.createLocalAuth }
})

// #225: 목업 때의 기록 공유 데모 주소(?share=·?inspection=·?photo=)는 실제 링크가 아니라 지웠어요.
// 그 주소로 열어도 손님 화면(기록 한 건 읽기)으로 들어가지 않고 평소 진입(로그인)이에요. 실제 링크는 /l#토큰(link-view.test)
afterEach(() => {
  cleanup()
  window.history.replaceState(null, "", "/")
})

test.each(["?share=case-1", "?inspection=insp-1", "?photo=photo-1"])(
  "%s 로 열면 손님 화면이 아니라 로그인이에요",
  async (query) => {
    window.history.replaceState(null, "", `/${query}`)
    render(<App />)
    expect(await screen.findByRole("button", { name: /^로그인$/ })).toBeTruthy()
    expect(screen.queryByText("읽기 전용 · 비회원")).toBeNull()
    expect(screen.queryByText(/공유된 (수리 기록|점검|부위 사진)/)).toBeNull()
  },
)
