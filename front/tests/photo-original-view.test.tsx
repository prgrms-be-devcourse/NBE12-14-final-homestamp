import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { ApiContext } from "../src/api/context"
import type { HomeStampApi } from "../src/api/types"
import type { PhotoUrlBody } from "../src/api/downloads"
import { PhotoGallery } from "../src/features/photo/photo-gallery"
import { rememberThumb } from "../src/lib/photo-originals"
import { erasedPhoto } from "../src/lib/photos"

// F-9(06 PHO-2 "누르면 원본으로 보기"): 목록은 썸네일, 확대 보기는 기존 view-urls ORIGINAL로 받은 원본
const later = () => new Date(Date.now() + 10 * 60_000).toISOString()

function setup(
  photos: string[],
  originalUrls: (ids: readonly string[]) => Promise<PhotoUrlBody[]>,
  masks?: Parameters<typeof PhotoGallery>[0]["masks"],
) {
  const spy = vi.fn(originalUrls)
  const api = { downloads: { originalUrls: spy } } as unknown as HomeStampApi
  render(
    <ApiContext.Provider value={api}>
      <PhotoGallery photos={photos} title="욕실 벽" masks={masks} />
    </ApiContext.Provider>,
  )
  return { spy }
}
const stage = () => screen.getByAltText(/확대 사진/) as HTMLImageElement
const ok = (
  photoId: string,
  url: string,
  expiresAt = later(),
): PhotoUrlBody => ({
  photoId,
  url,
  expiresAt,
  erased: null,
})

describe("사진 확대 보기의 원본(F-9)", () => {
  test("목록은 썸네일 그대로이고, 확대하면 그 사진 한 장만 원본으로 받아 보여요", async () => {
    rememberThumb("https://s3/thumb-a.jpg", "photo-a")
    rememberThumb("https://s3/thumb-b.jpg", "photo-b")
    const { spy } = setup(
      ["https://s3/thumb-a.jpg", "https://s3/thumb-b.jpg"],
      async ([id]) => [ok(id, `https://s3/original-${id}.jpg`)],
    )
    expect(spy).not.toHaveBeenCalled()
    expect(
      (screen.getByAltText("욕실 벽 · 사진 1") as HTMLImageElement).src,
    ).toBe("https://s3/thumb-a.jpg")
    fireEvent.click(screen.getByRole("button", { name: /사진 1 확대 보기/ }))
    expect(await screen.findByText("원본을 불러오는 중이에요")).toBeTruthy()
    await waitFor(() =>
      expect(stage().src).toBe("https://s3/original-photo-a.jpg"),
    )
    expect(spy).toHaveBeenCalledTimes(1)
    expect(spy).toHaveBeenCalledWith(["photo-a"])
    fireEvent.click(screen.getByRole("button", { name: "다음 사진" }))
    await waitFor(() =>
      expect(stage().src).toBe("https://s3/original-photo-b.jpg"),
    )
    expect(spy).toHaveBeenLastCalledWith(["photo-b"])
  })

  test("원본을 받지 못하면(지운 사진·볼 수 없음·오류) 썸네일로 보이고 그렇다고 알려요", async () => {
    rememberThumb("https://s3/thumb-c.jpg", "photo-c")
    setup(["https://s3/thumb-c.jpg"], async () => {
      throw new Error("404")
    })
    fireEvent.click(screen.getByRole("button", { name: /사진 1 확대 보기/ }))
    expect(
      await screen.findByText("원본을 불러오지 못해 작은 사진으로 보여요"),
    ).toBeTruthy()
    expect(stage().src).toBe("https://s3/thumb-c.jpg")
  })

  test("서버가 주소 없이 답하면(지운 사진) 원본을 보이지 않아요", async () => {
    rememberThumb("https://s3/thumb-d.jpg", "photo-d")
    setup(["https://s3/thumb-d.jpg"], async ([id]) => [
      {
        photoId: id,
        url: null,
        expiresAt: null,
        erased: { side: null, at: "2026-12-01T00:00:00Z" },
      },
    ])
    fireEvent.click(screen.getByRole("button", { name: /사진 1 확대 보기/ }))
    await screen.findByText("원본을 불러오지 못해 작은 사진으로 보여요")
    expect(stage().src).toBe("https://s3/thumb-d.jpg")
  })

  test("지운 사진(정해진 표시)은 원본을 받지 않고 실패 안내도 없어요", async () => {
    const trace = erasedPhoto(
      { side: "LANDLORD", at: "2026-12-01T00:00:00Z", reason: "PRIVACY" },
      "12월 1일",
    )
    const { spy } = setup([trace], async () => [])
    fireEvent.click(screen.getByRole("button", { name: /사진 1 확대 보기/ }))
    await screen.findByAltText(/확대 사진/)
    expect(spy).not.toHaveBeenCalled()
    expect(screen.queryByText(/원본을 불러오/)).toBeNull()
  })

  test("ID를 모르는 사진(목업)은 원본을 받지 않고 지금처럼 보여요", async () => {
    const { spy } = setup(["data:image/png;base64,AA"], async () => [])
    fireEvent.click(screen.getByRole("button", { name: /사진 1 확대 보기/ }))
    await screen.findByAltText(/확대 사진/)
    expect(spy).not.toHaveBeenCalled()
    expect(screen.queryByText("원본을 불러오는 중이에요")).toBeNull()
  })

  test("받은 원본 주소가 곧 만료되면 다시 보일 때 새로 받아요", async () => {
    rememberThumb("https://s3/thumb-e.jpg", "photo-e")
    let n = 0
    const { spy } = setup(["https://s3/thumb-e.jpg"], async ([id]) => {
      n += 1
      return [
        ok(
          id,
          `https://s3/original-e-${n}.jpg`,
          n === 1 ? new Date(Date.now() + 1_000).toISOString() : later(),
        ),
      ]
    })
    fireEvent.click(screen.getByRole("button", { name: /사진 1 확대 보기/ }))
    await waitFor(() => expect(spy).toHaveBeenCalledTimes(2))
    await waitFor(() => expect(stage().src).toBe("https://s3/original-e-2.jpg"))
  })
})
