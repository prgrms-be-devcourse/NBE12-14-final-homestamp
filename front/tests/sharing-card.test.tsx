import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import {
  RESUME_PREVIEW_CHANGED,
  resumePreviewLine,
  type ResumeSharingPreview,
} from "../src/api/sharing"
import { RESUME_FAILED, SharingCard } from "../src/features/room/sharing-card"

// 공유 그만두기·다시 공유하기(06 4-3 stop-sharing·resume-sharing, CONS-3·3h, #314)
const preview = (
  over: Partial<ResumeSharingPreview>,
): ResumeSharingPreview => ({
  since: "2026-11-20T00:00:00Z",
  newRepairCases: 0,
  progressNotes: 0,
  photos: 0,
  recordCount: 0,
  settled: false,
  ...over,
})

describe("resumePreviewLine", () => {
  test("0인 칸은 빼고 남은 칸만 보여요(03 6-2)", () => {
    expect(
      resumePreviewLine(
        preview({ newRepairCases: 1, progressNotes: 2, photos: 3 }),
      ),
    ).toBe("그만둔 동안 남긴 새 하자 1건, 진행 상황 2건, 사진 3장이 보여요.")
    expect(resumePreviewLine(preview({ photos: 2 }))).toBe(
      "그만둔 동안 남긴 사진 2장이 보여요.",
    )
    expect(resumePreviewLine(preview({}))).toBe(
      "그만둔 동안 남긴 기록이 없어요.",
    )
  })
})

describe("SharingCard", () => {
  test("서버가 두 버튼을 주지 않으면 아무것도 그리지 않아요", () => {
    const { container } = render(
      <SharingCard
        canStop={false}
        canResume={false}
        counterpartName="집주인"
        onStop={vi.fn()}
        onResume={vi.fn()}
      />,
    )
    expect(container.innerHTML).toBe("")
  })

  test("공유 그만두기는 확인 창을 거쳐 보내요", async () => {
    const onStop = vi.fn(async () => true)
    render(
      <SharingCard
        canStop
        canResume={false}
        counterpartName="집주인"
        onStop={onStop}
        onResume={vi.fn()}
      />,
    )
    fireEvent.click(screen.getByRole("button", { name: "공유 그만두기" }))
    expect(screen.getByText("이 호실 기록 공유를 그만둘까요?")).toBeTruthy()
    expect(onStop).not.toHaveBeenCalled()

    const submits = screen.getAllByRole("button", { name: "공유 그만두기" })
    fireEvent.click(submits.at(-1)!)
    await waitFor(() => expect(onStop).toHaveBeenCalledTimes(1))
  })

  test("다시 공유는 미리보기의 recordCount를 보내요", async () => {
    const loadPreview = vi.fn(async () =>
      preview({ newRepairCases: 1, recordCount: 4 }),
    )
    const onResume = vi.fn(async () => true)
    render(
      <SharingCard
        canStop={false}
        canResume
        counterpartName="집주인"
        loadPreview={loadPreview}
        onStop={vi.fn()}
        onResume={onResume}
      />,
    )
    fireEvent.click(screen.getByRole("button", { name: "다시 공유하기" }))
    expect(
      await screen.findByText("그만둔 동안 남긴 새 하자 1건이 보여요."),
    ).toBeTruthy()

    fireEvent.click(
      screen.getByRole("button", { name: "동의하고 다시 공유하기" }),
    )
    await waitFor(() => expect(onResume).toHaveBeenCalledWith(4))
    expect(loadPreview).toHaveBeenCalledTimes(1)
  })

  test("거절되면 미리보기를 다시 받고, 기록 수가 바뀌었으면 알려요(CONS-3h)", async () => {
    const loadPreview = vi
      .fn<() => Promise<ResumeSharingPreview>>()
      .mockResolvedValueOnce(preview({ photos: 1, recordCount: 1 }))
      .mockResolvedValueOnce(preview({ photos: 2, recordCount: 2 }))
    const onResume = vi.fn(async () => false)
    render(
      <SharingCard
        canStop={false}
        canResume
        counterpartName="집주인"
        loadPreview={loadPreview}
        onStop={vi.fn()}
        onResume={onResume}
      />,
    )
    fireEvent.click(screen.getByRole("button", { name: "다시 공유하기" }))
    await screen.findByText("그만둔 동안 남긴 사진 1장이 보여요.")

    fireEvent.click(
      screen.getByRole("button", { name: "동의하고 다시 공유하기" }),
    )
    expect(
      await screen.findByText("그만둔 동안 남긴 사진 2장이 보여요."),
    ).toBeTruthy()
    expect(await screen.findByText(RESUME_PREVIEW_CHANGED)).toBeTruthy()
    // 기록 수가 바뀐 경우에는 "잠시 뒤 다시" 안내를 함께 띄우지 않아요(#826 B 리뷰)
    expect(screen.queryByText(RESUME_FAILED)).toBeNull()
    expect(onResume).toHaveBeenCalledWith(1)
  })

  test("거절됐는데 기록 수가 그대로면 잠시 뒤 다시 하라고만 알려요", async () => {
    const loadPreview = vi.fn(async () =>
      preview({ photos: 1, recordCount: 1 }),
    )
    const onResume = vi.fn(async () => false)
    render(
      <SharingCard
        canStop={false}
        canResume
        counterpartName="집주인"
        loadPreview={loadPreview}
        onStop={vi.fn()}
        onResume={onResume}
      />,
    )
    fireEvent.click(screen.getByRole("button", { name: "다시 공유하기" }))
    await screen.findByText("그만둔 동안 남긴 사진 1장이 보여요.")

    fireEvent.click(
      screen.getByRole("button", { name: "동의하고 다시 공유하기" }),
    )
    expect(await screen.findByText(RESUME_FAILED)).toBeTruthy()
    expect(screen.queryByText(RESUME_PREVIEW_CHANGED)).toBeNull()
    expect(loadPreview).toHaveBeenCalledTimes(2)
  })
})
