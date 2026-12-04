import { useState } from "react"
import { act, fireEvent, render, screen } from "@testing-library/react"
import { describe, expect, test, vi } from "vitest"
import { PhotoField } from "../src/components/common/photo-field"

// 파일 읽기(캔버스 다시 그리기)는 jsdom에 없어 이름만 data URL로 바꿔요. 장 수·형식 규칙은 진짜 readPhotos와 같게 둬요
vi.mock("../src/lib/photos", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../src/lib/photos")>()),
  readPhotos: async (files: FileList | null, already = 0) => {
    const list = Array.from(files ?? [])
    if (list.length + already > 10 || list.some((f) => f.type === "image/gif"))
      throw new Error(
        "JPEG·PNG·WebP 사진을 10장까지, 장당 10MB 이하로 선택해 주세요.",
      )
    return list.map((f) => `data:image/png;base64,${f.name}`)
  },
}))

const REQUIRED = "수리 전 사진을 1장 이상 첨부해 주세요."
const file = (name: string, type = "image/png") =>
  new File(["x"], name, { type })
function Harness({ initialError = "" }: { initialError?: string }) {
  const [photos, setPhotos] = useState<string[]>([])
  const [error, setError] = useState(initialError)
  return (
    <>
      <PhotoField
        label="수리 전 사진"
        required
        photos={photos}
        onChange={setPhotos}
        onError={setError}
        requiredMessage={REQUIRED}
      />
      <p data-testid="error">{error}</p>
    </>
  )
}
const input = () =>
  document.querySelector('input[type="file"]') as HTMLInputElement
const pick = async (...files: File[]) => {
  await act(async () => {
    fireEvent.change(input(), { target: { files } })
  })
}

// #909 리뷰: 브라우저 기본 파일 칸을 감추고 칸 전체로 고르며, 사진을 고르면 사진 오류만 지워요
describe("공통 사진 칸(PhotoField)", () => {
  test("파일 입력은 감춰도 키보드·화면 읽기로 닿고 accept·multiple은 그대로예요", () => {
    render(<Harness />)
    const el = input()
    expect(el.className).toContain("sr-only")
    expect(el.accept).toBe("image/jpeg,image/png,image/webp")
    expect(el.multiple).toBe(true)
    expect(el.disabled).toBe(false)
    expect(el.tabIndex).not.toBe(-1)
    // 칸 전체가 그 입력의 label이에요(누르면 파일 고르기가 열려요)
    expect(el.closest("label.upload-zone")).toBeTruthy()
    expect(
      screen.getByText("아직 고른 사진이 없어요", { exact: false }),
    ).toBeTruthy()
  })
  test("사진을 고르면 '1장 이상' 안내가 바로 지워지고 장 수가 보여요", async () => {
    render(<Harness initialError={REQUIRED} />)
    await pick(file("a.png"), file("b.png"))
    expect(screen.getByTestId("error").textContent).toBe("")
    expect(screen.getByText("2/10장 선택됨", { exact: false })).toBeTruthy()
    expect(screen.getAllByRole("img")).toHaveLength(2)
  })
  test("사진과 상관없는 오류(부위·서버 실패)는 사진을 골라도 남아요", async () => {
    render(<Harness initialError="구역과 부위를 선택해 주세요." />)
    await pick(file("a.png"))
    expect(screen.getByTestId("error").textContent).toBe(
      "구역과 부위를 선택해 주세요.",
    )
  })
  test("형식 오류는 남고, 그 뒤 제대로 고르면 지워져요", async () => {
    render(<Harness />)
    await pick(file("a.gif", "image/gif"))
    expect(screen.getByTestId("error").textContent).toContain("JPEG·PNG·WebP")
    expect(screen.queryAllByRole("img")).toHaveLength(0)
    await pick(file("b.png"))
    expect(screen.getByTestId("error").textContent).toBe("")
  })
  test("빼고 다시 넣을 수 있고, 10장이면 더 고르지 못해요", async () => {
    render(<Harness />)
    await pick(...Array.from({ length: 10 }, (_, i) => file(`${i}.png`)))
    expect(input().disabled).toBe(true)
    expect(screen.getByText("사진을 10장까지 골랐어요")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "첨부 사진 3 제외" }))
    expect(screen.getAllByRole("img")).toHaveLength(9)
    expect(input().disabled).toBe(false)
    await pick(file("again.png"))
    expect(screen.getAllByRole("img")).toHaveLength(10)
  })

  // 고정 ID("photos")였을 때는 한 화면의 두 칸이 같은 ID라 뒤 칸의 label이 앞 칸 입력을 열었어요(3차 QA, 후보 5)
  test("한 화면에 사진 칸이 둘이면 칸마다 ID가 다르고, 각 label·안내가 제 입력에 이어져요", async () => {
    const files: Record<string, number> = { a: 0, b: 0 }
    function Two() {
      const [a, setA] = useState<string[]>([])
      const [b, setB] = useState<string[]>([])
      return (
        <>
          <PhotoField
            label="앞 칸"
            required={false}
            photos={a}
            onChange={(p) => {
              files.a = p.length
              setA(p)
            }}
            onError={() => {}}
          />
          <PhotoField
            label="뒤 칸"
            required={false}
            photos={b}
            onChange={(p) => {
              files.b = p.length
              setB(p)
            }}
            onError={() => {}}
          />
        </>
      )
    }
    render(<Two />)
    const [first, second] = Array.from(
      document.querySelectorAll<HTMLInputElement>('input[type="file"]'),
    )
    expect(first.id).not.toBe(second.id)
    for (const el of [first, second]) {
      const labels = Array.from(
        document.querySelectorAll(`label[for="${CSS.escape(el.id)}"]`),
      )
      expect(labels).toHaveLength(2)
      expect(
        document.getElementById(el.getAttribute("aria-describedby")!),
      ).toBeTruthy()
    }
    expect(screen.getAllByLabelText(/뒤 칸/)[0]).toBe(second)
    await act(async () => {
      fireEvent.change(second, { target: { files: [file("b.png")] } })
    })
    expect(files).toEqual({ a: 0, b: 1 })
  })
})
