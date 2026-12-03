import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { SHARE_CONSENT_VERSION } from "../src/api/http-invitations"
import { endpoints } from "../src/api/endpoints"
import { isConnected } from "../src/api/connected"
import {
  RECONSENT_FAILED,
  RECONSENT_INTRO,
  SharingCard,
} from "../src/features/room/sharing-card"
import { SHARED_ITEMS } from "../src/lib/share-consent"

// 바뀐 공유 동의 문구로 다시 동의(03 6-2, 06 CONS-2d, POST /api/rooms/{id}/share-consent)
const card = (over: Partial<Parameters<typeof SharingCard>[0]> = {}) =>
  render(
    <SharingCard
      canStop={false}
      canResume={false}
      counterpartName="집주인"
      onStop={vi.fn()}
      onResume={vi.fn()}
      {...over}
    />,
  )

describe("다시 동의", () => {
  test("서버가 reconsent-sharing을 주지 않으면 묻지 않아요", () => {
    const { container } = card({ canReconsent: false, onReconsent: vi.fn() })
    expect(container.innerHTML).toBe("")
  })

  test("바뀐 문구를 보여 주고 동의하면 보내요. 다시 공유 문구는 섞지 않아요", async () => {
    const onReconsent = vi.fn(async () => true)
    card({ canReconsent: true, onReconsent })

    expect(screen.getByText(RECONSENT_INTRO)).toBeTruthy()
    fireEvent.click(
      screen.getByRole("button", { name: "바뀐 문구 보고 동의하기" }),
    )
    const dialog = await screen.findByRole("dialog")
    expect(dialog.textContent).toContain(SHARED_ITEMS)
    expect(dialog.textContent).toContain("전에 한 동의가 그대로 남고")
    expect(dialog.textContent).not.toContain("그만둔 동안 남긴 기록도 보여요")
    expect(onReconsent).not.toHaveBeenCalled()

    fireEvent.click(
      screen.getByRole("button", { name: "동의하고 계속 함께 보기" }),
    )
    await waitFor(() => expect(onReconsent).toHaveBeenCalledTimes(1))
  })

  test("저장하지 못하면 안내하고 창을 닫지 않아요", async () => {
    card({ canReconsent: true, onReconsent: vi.fn(async () => false) })
    fireEvent.click(
      screen.getByRole("button", { name: "바뀐 문구 보고 동의하기" }),
    )
    fireEvent.click(
      await screen.findByRole("button", { name: "동의하고 계속 함께 보기" }),
    )
    expect(await screen.findByText(RECONSENT_FAILED)).toBeTruthy()
    expect(screen.getByRole("dialog")).toBeTruthy()
  })

  test("공유 그만두기를 서버가 주면 함께 보여요", () => {
    card({ canReconsent: true, onReconsent: vi.fn(), canStop: true })
    expect(screen.getByRole("button", { name: "공유 그만두기" })).toBeTruthy()
  })

  test("새 판은 날짜 모양이고 연결된 서버로 보내는 주소예요", () => {
    expect(SHARE_CONSENT_VERSION).toBe("2026-12-03")
    expect(endpoints.shareConsent("r1")).toBe("/api/rooms/r1/share-consent")
    expect(isConnected("POST", "/api/rooms/r1/share-consent")).toBe(true)
  })
})
