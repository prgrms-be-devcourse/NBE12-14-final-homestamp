import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { FormDialog } from "../src/components/common/form-dialog"
import { ActionDialog } from "../src/components/common/action-dialog"
import { PhotoPrivacyCheck } from "../src/components/common/photo-privacy-check"
import {
  PHOTO_PRIVACY_MESSAGE,
  PHOTO_PRIVACY_QUESTION,
} from "../src/lib/photo-privacy-check"
import { Dialog, DialogContent } from "../src/components/ui/dialog"

// F-3(06 PHO-4·PHO-4a, 03 "잘못 올린 사진"): 고른 사진이 있으면 다시 보여 주고 한 번 묻고,
// 체크하지 않으면 등록하지 않아요. 사진 없이 보내는 흐름은 그대로예요
const PHOTOS = ["data:image/png;base64,AA", "data:image/png;base64,BB"]

function formDialog(photos: string[]) {
  const onSubmit = vi.fn()
  const onError = vi.fn()
  render(
    <Dialog open>
      <DialogContent>
        <FormDialog
          title="새 하자 기록"
          error=""
          onError={onError}
          onCancel={vi.fn()}
          onSubmit={onSubmit}
        >
          <PhotoPrivacyCheck photos={photos} />
        </FormDialog>
      </DialogContent>
    </Dialog>,
  )
  const submit = () =>
    fireEvent.click(screen.getByRole("button", { name: "기록 남기기" }))
  return { onSubmit, onError, submit }
}

function actionDialog(photos: string[], inline = false) {
  const onSubmit = vi.fn()
  render(
    <ActionDialog
      open
      inline={inline}
      title="사진 추가"
      onClose={vi.fn()}
      onSubmit={onSubmit}
    >
      <PhotoPrivacyCheck photos={photos} />
    </ActionDialog>,
  )
  const submit = () =>
    fireEvent.click(screen.getByRole("button", { name: "기록 남기기" }))
  return { onSubmit, submit }
}

describe("사진 제출 전 개인정보 확인(F-3)", () => {
  test("고른 사진을 다시 보여 주고 03의 물음을 한 번 물어요", () => {
    render(<PhotoPrivacyCheck photos={PHOTOS} />)
    expect(screen.getByText(PHOTO_PRIVACY_QUESTION)).toBeTruthy()
    expect(screen.getAllByAltText(/올릴 사진/)).toHaveLength(2)
    expect(
      (screen.getByRole("checkbox", { name: "확인했어요" }) as HTMLInputElement)
        .checked,
    ).toBe(false)
  })

  test("사진이 없으면 묻지 않아요", () => {
    const { container } = render(<PhotoPrivacyCheck photos={[]} />)
    expect(container.textContent).toBe("")
  })

  test("FormDialog: 체크하지 않으면 보내지 않고 안내하고, 체크하면 보내요", () => {
    const { onSubmit, onError, submit } = formDialog(PHOTOS)
    submit()
    expect(onSubmit).not.toHaveBeenCalled()
    expect(onError).toHaveBeenLastCalledWith(PHOTO_PRIVACY_MESSAGE)
    fireEvent.click(screen.getByRole("checkbox", { name: "확인했어요" }))
    submit()
    expect(onSubmit).toHaveBeenCalledTimes(1)
  })

  test("FormDialog: 사진 없이 등록하는 흐름은 그대로예요", () => {
    const { onSubmit, submit } = formDialog([])
    submit()
    expect(onSubmit).toHaveBeenCalledTimes(1)
  })

  test.each([false, true])(
    "ActionDialog(inline %s): 체크하지 않으면 보내지 않고, 체크하면 보내요",
    async (inline) => {
      const { onSubmit, submit } = actionDialog(PHOTOS, inline)
      submit()
      expect(await screen.findByText(PHOTO_PRIVACY_MESSAGE)).toBeTruthy()
      expect(onSubmit).not.toHaveBeenCalled()
      fireEvent.click(screen.getByRole("checkbox", { name: "확인했어요" }))
      submit()
      await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1))
    },
  )

  test("사진을 더 고르면 다시 체크해야 해요", () => {
    const { rerender } = render(
      <PhotoPrivacyCheck photos={PHOTOS.slice(0, 1)} />,
    )
    fireEvent.click(screen.getByRole("checkbox", { name: "확인했어요" }))
    rerender(<PhotoPrivacyCheck photos={PHOTOS} />)
    expect(
      (screen.getByRole("checkbox", { name: "확인했어요" }) as HTMLInputElement)
        .checked,
    ).toBe(false)
  })

  test("장수가 같아도 사진을 바꾸면 다시 체크해야 해요", () => {
    const { rerender } = render(
      <PhotoPrivacyCheck photos={["data:image/png;base64,AA"]} />,
    )
    fireEvent.click(screen.getByRole("checkbox", { name: "확인했어요" }))
    rerender(<PhotoPrivacyCheck photos={["data:image/png;base64,CC"]} />)
    expect(
      (screen.getByRole("checkbox", { name: "확인했어요" }) as HTMLInputElement)
        .checked,
    ).toBe(false)
  })
})
