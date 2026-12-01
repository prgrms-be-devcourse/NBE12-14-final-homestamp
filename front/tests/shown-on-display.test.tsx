import { afterEach, expect, test, vi } from "vitest"
import { renderHook } from "@testing-library/react"
import type { ReactNode } from "react"
import { ApiContext } from "../src/api/context"
import { clearShown, holdShown } from "../src/api/member-sms-link"
import { useShownOnDisplay } from "../src/features/link/use-shown-on-display"
import type { HomeStampApi } from "../src/api/types"

// 한 건짜리 묶음 shown(#678 A 6124965089): 그 요청을 그리는 화면이 자기 데이터를 받아 그린 뒤 한 번만, 받지 못하면 부르지 않음
const ROOM = "11111111-1111-4111-8111-111111111111"
const NOTICE = "22222222-2222-4222-8222-222222222222"
const REQUEST = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
const REPAIR = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
const PATH = `/rooms/${ROOM}/repairs/${REPAIR}`

afterEach(() => {
  clearShown()
  window.history.replaceState(null, "", "/")
})

function setup() {
  const markRequestsShown = vi.fn(async () => ({ viewed: 1 }))
  const api = { markRequestsShown } as unknown as HomeStampApi
  const wrapper = ({ children }: { children: ReactNode }) => (
    <ApiContext.Provider value={api}>{children}</ApiContext.Provider>
  )
  window.history.replaceState(null, "", PATH)
  holdShown({
    accountId: "me",
    roomId: ROOM,
    path: PATH,
    screen: "repair",
    subjectId: REPAIR,
    requestIds: [REQUEST],
    openedNoticeId: NOTICE,
  })
  const view = (props: { displayed: boolean; failed: boolean }) =>
    renderHook(
      (p: { displayed: boolean; failed: boolean }) =>
        useShownOnDisplay({
          accountId: "me",
          roomId: ROOM,
          screen: "repair",
          subjectId: REPAIR,
          ...p,
        }),
      { wrapper, initialProps: props },
    )
  return { markRequestsShown, view }
}

test("상세를 그리기 전에는 부르지 않고 그린 뒤 한 번만 부르며 다시 그려도 한 번이다", () => {
  const { markRequestsShown, view } = setup()
  const { rerender } = view({ displayed: false, failed: false })
  expect(markRequestsShown).not.toHaveBeenCalled()

  rerender({ displayed: true, failed: false })
  rerender({ displayed: false, failed: false })
  rerender({ displayed: true, failed: false })
  expect(markRequestsShown).toHaveBeenCalledOnce()
  expect(markRequestsShown).toHaveBeenCalledWith(
    { accountId: "me" },
    ROOM,
    [REQUEST],
    NOTICE,
  )
})

test("상세 조회가 실패하면(404·권한·연결 오류) 부르지 않고 나중에 그려져도 부르지 않는다", () => {
  const { markRequestsShown, view } = setup()
  const { rerender } = view({ displayed: false, failed: true })
  rerender({ displayed: true, failed: false })
  expect(markRequestsShown).not.toHaveBeenCalled()
})

test("그사이 다른 화면으로 옮겼으면 그 상세가 그려져도 부르지 않는다", () => {
  const { markRequestsShown, view } = setup()
  const { rerender } = view({ displayed: false, failed: false })
  window.history.replaceState(null, "", `/rooms/${ROOM}/timeline`)
  rerender({ displayed: true, failed: false })
  expect(markRequestsShown).not.toHaveBeenCalled()
})
