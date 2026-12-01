import type { Inspection } from "@/data/demo"
import type { PhotoAction } from "@/api/actions"
import { endpoints } from "@/api/endpoints"
import { erasePhotoRequest, post, type RecordRequest } from "@/api/records"
import { Button } from "@/components/ui/button"
import { Fold } from "@/components/common/fold"
import { PhotoManageList } from "@/features/photo/photo-masks"

export function InspectionPhotoActions({
  item,
  readOnly,
  onAct,
}: {
  item: Inspection
  readOnly?: boolean
  onAct: (
    request: RecordRequest,
    text: string,
    update: () => void,
    targetId: string,
  ) => Promise<boolean> | void
}) {
  const photos = item.server?.photos?.filter(
    (photo) => !readOnly || photo.availableActions.includes("erase"),
  )
  if (!photos?.length) return null

  async function send(
    ids: string[],
    action: PhotoAction,
    label: string,
    redacted?: string,
  ) {
    const ok = await onAct(
      ids.map((id) =>
        action === "erase"
          ? erasePhotoRequest(id, redacted)
          : post(endpoints.photoAction(id, action)),
      ),
      label,
      () => {},
      item.id,
    )
    if (ok === false) return "사진을 변경하지 못했어요. 다시 시도해 주세요."
  }

  return (
    <Fold title="사진 관리">
      <PhotoManageList
        items={photos.map(({ id, index, hiddenOnLink, availableActions }) => {
          const wrong = item.wrongPhotos?.includes(index) ?? false
          const link = hiddenOnLink ? "show-on-link" : "hide-on-link"
          const linkLabel = hiddenOnLink ? "다시 공개" : "링크에서 숨김"
          return {
            key: id,
            src: item.photos[index],
            label: `사진 ${index + 1}`,
            wrong,
            canWrong:
              !readOnly &&
              availableActions.includes(wrong ? "unmark-wrong" : "mark-wrong"),
            canErase: availableActions.includes("erase"),
            note: hiddenOnLink ? "링크에서 숨김" : undefined,
            extra:
              !readOnly && availableActions.includes(link) ? (
                <Button
                  size="sm"
                  variant="outline"
                  onClick={() => void send([id], link, linkLabel)}
                >
                  {linkLabel}
                </Button>
              ) : undefined,
          }
        })}
        onWrong={(ids, mark) =>
          send(
            ids,
            mark ? "mark-wrong" : "unmark-wrong",
            mark ? "잘못 올린 사진 표시" : "잘못 올린 사진 표시 떼기",
          )
        }
        onErase={(ids, redacted) =>
          send(ids, "erase", "개인정보 사진 지우기", redacted)
        }
        allowRedaction
      />
    </Fold>
  )
}
