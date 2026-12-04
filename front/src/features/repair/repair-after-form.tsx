import { useState } from "react"
import { FormDialog } from "@/components/common/form-dialog"
import { PhotoField } from "@/components/common/photo-field"
import { useApi } from "@/api/hooks"
import { errorMessage } from "@/api/errors"
import { useSubmitKey } from "@/lib/use-submit-key"

// 서버의 사진 추가(06 4-6 `{uploadTickets}`)에는 수리 후 기록 제목·설명 칸이 없어요. 적어도 남지 않으니 사진만 받아요

// 수리 후 사진 기록(REP-7). 수리 건 API로 보내요(POST /api/repair-cases/{id}/photos).
const AFTER_PHOTO_REQUIRED = "수리 후 사진을 1장 이상 첨부해 주세요."

export function RepairAfterForm({
  repairId,
  accountId,
  onDone,
  onCancel,
}: {
  repairId: string
  accountId?: string
  onDone: () => void
  onCancel: () => void
}) {
  const api = useApi()
  const [photos, setPhotos] = useState<string[]>([])
  const [error, setError] = useState("")
  const { key } = useSubmitKey()
  return (
    <FormDialog
      title="수리 후 사진 기록"
      error={error}
      onError={setError}
      onCancel={onCancel}
      onSubmit={(text) => {
        if (!photos.length) {
          setError(AFTER_PHOTO_REQUIRED)
          return
        }
        if (!accountId) return
        return api.repairCases
          .addPhotos(
            { accountId },
            repairId,
            {
              photos,
              afterRecord: {
                title: text("title") || "수리 후 사진",
                description: text("description"),
              },
            },
            key,
          )
          .then(onDone)
          .catch((e) => setError(errorMessage(e)))
      }}
    >
      <PhotoField
        label="수리 후 사진"
        required
        photos={photos}
        onChange={setPhotos}
        onError={setError}
        requiredMessage={AFTER_PHOTO_REQUIRED}
      />
    </FormDialog>
  )
}
