import { useState } from "react"
import { Input } from "@/components/ui/input"
import { Textarea } from "@/components/ui/textarea"
import { Choice } from "@/components/common/blocks"
import { Fold } from "@/components/common/fold"
import { Notice } from "@/components/common/notice"
import { FormDialog } from "@/components/common/form-dialog"
import { PartField } from "@/components/common/part-field"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { RoomPartsCard } from "@/features/room/room-parts-card"
import { PhotoField } from "@/components/common/photo-field"
import { useApi } from "@/api/hooks"
import { errorMessage } from "@/api/errors"
import type { Inspection, Room } from "@/data/demo"
import { ZONE_PART_ERROR } from "@/lib/record-commands"
import { partLabel, splitPartLabel, type RoomPart } from "@/lib/room-parts"
import { CAUSE_BASES as BASES } from "@/lib/repair-rules"

// 하자 등록 창을 미리 채워 여는 값. 같은 곳 재발이면 이전 수리 건과 그 부위로(상태와 규칙 D 재발),
// 입주 점검 항목의 [이 하자 수리 남기기]면 그 항목의 부위·제목으로 시작해요(입주 때 있던 하자도 같은 부위로 새 수리 건을 남겨요)
export interface RepairPrefill {
  recurrenceOf?: string
  recurrenceTitle?: string
  // 이전 기록의 부위. ID가 없는 이전 기록은 화면 글자("구역 · 부위")로 같은 부위를 찾아요
  roomPartId?: string
  zone: string
  // 입주 점검 항목에서 시작하면 그 항목의 제목으로 채워요
  title?: string
  fromInspectionTitle?: string
}

// 하자 등록(S-11, REP-1). 수리 건 API로 보내요(POST /api/rooms/{id}/repair-cases).
// 상대에게 알릴지는 등록한 뒤에 따로 물어요(06 S-10 "첫 초대 전 | 등록 뒤 …"). 그래서 이 창에서는 고르지 않아요.
// 원인을 알면 접힌 칸에 남길 수 있고, 등록이 끝난 뒤 원인 설명 API로 이어서 보내요(REP-8, 없어도 돼요)
const BEFORE_PHOTO_REQUIRED = "수리 전 사진을 1장 이상 첨부해 주세요."

export function RepairCreateForm({
  room,
  accountId,
  prefill,
  moveInItems = [],
  manageParts,
  onCreated,
  onCancel,
}: {
  room: Room
  accountId?: string
  prefill?: RepairPrefill
  // 이 호실의 입주 점검 항목. 고른 부위와 같은 항목을 "입주 때 이 부위에 …"로 보여 줘요
  moveInItems?: Inspection[]
  // 부위 목록 관리. 이 창 위에 겹쳐 열어 쓰던 제목·설명·사진을 잃지 않아요(UX-6). 바꾼 부위는 부위 칸이 다시 받아요
  manageParts?: { canEdit: boolean; lockedReason: string }
  onCreated: (repairId: string, causeError?: string) => void
  onCancel: () => void
}) {
  const api = useApi()
  // 부위 칸이 넘긴 부위만 둬요. 이전 수리 건의 부위 ID는 부위 칸이 고를 수 있는지 본 뒤에 넘겨요(#402)
  const [part, setPart] = useState<RoomPart>()
  const [photos, setPhotos] = useState<string[]>([])
  const [basis, setBasis] = useState(BASES[0])
  const [error, setError] = useState("")
  // 부위를 고르지 않고 저장하면 부위 칸 바로 아래에 알려요(창 아래 오류는 모바일에서 화면 밖이라 안 보여요)
  const [partError, setPartError] = useState("")
  const [managing, setManaging] = useState(false)
  const samePart = part
    ? moveInItems.filter(
        (i) =>
          i.kind === "in" &&
          (i.roomPartId
            ? i.roomPartId === part.id
            : i.zone === partLabel(part)),
      )
    : []
  return (
    <FormDialog
      title="새 하자 기록"
      error={error}
      onError={setError}
      onCancel={onCancel}
      onSubmit={(text) => {
        if (!part) {
          setError("")
          setPartError(ZONE_PART_ERROR)
          return
        }
        setPartError("")
        if (!photos.length) {
          setError(BEFORE_PHOTO_REQUIRED)
          return
        }
        if (!accountId) return
        const session = { accountId }
        const cause = text("cause").trim()
        api.repairCases
          .create(session, room.id, {
            title: text("title"),
            roomPartId: part.id,
            description: text("description"),
            photos,
            recurrenceOf: prefill?.recurrenceOf || undefined,
          })
          .then(async (v) => {
            if (!cause) return onCreated(v.repair.id)
            // 원인 설명은 따로 기록이라 등록 뒤에 이어서 보내요. 실패해도 하자 기록은 남았으니 상세에서 다시 남기게 알려요
            try {
              await api.repairCases.addCauseNote(session, v.repair.id, {
                basis,
                text: cause,
                photos: [],
              })
              onCreated(v.repair.id)
            } catch (e) {
              onCreated(
                v.repair.id,
                `원인 설명은 남기지 못했어요. 상세의 "왜 생겼나"에서 다시 남겨 주세요. (${errorMessage(e)})`,
              )
            }
          })
          .catch((e) => setError(errorMessage(e)))
      }}
    >
      {prefill?.recurrenceOf && (
        <Notice>
          이전 수리 건 「{prefill.recurrenceTitle}」 이후 재발로 새 수리 건을
          등록해요. 이전 건은 다시 열지 않고 참조만 해요.
        </Notice>
      )}
      {prefill?.fromInspectionTitle && (
        <Notice>
          입주 점검의 「{prefill.fromInspectionTitle}」을 고치려는 수리
          건이에요. 입주 점검 기록은 그날의 기록으로 그대로 남아요.
        </Notice>
      )}
      <PartField
        roomId={room.id}
        value={part?.id ?? ""}
        // 구역을 골라도 첫 부위를 골라 두지 않고 직접 고르게 해요(UX-6, 입주 점검 항목과 같은 방식).
        // 재발·입주 점검 항목에서 넘어온 부위는 defaultPart로 따로 골라 둬요
        pickPart={false}
        onChange={(p) => {
          setPart(p)
          if (p) setPartError("")
        }}
        // 문맥이 있을 때(재발·입주 점검 항목)만 그 부위를 골라 둬요. 문맥 없는 새 기록은 고정 기본값 없이 직접 고르게 해요
        defaultPart={
          prefill
            ? { ...splitPartLabel(prefill.zone), id: prefill.roomPartId }
            : undefined
        }
      />
      {partError && (
        <p role="alert" className="form-error -mt-2">
          {partError}
        </p>
      )}
      {manageParts && (
        <button
          type="button"
          className="-mt-2 self-start text-[13px] text-brand underline-offset-2 hover:underline"
          onClick={() => setManaging(true)}
        >
          부위 목록 관리로 가기
        </button>
      )}
      {manageParts && (
        <Dialog open={managing} onOpenChange={setManaging}>
          <DialogContent className="app-dialog max-h-[85dvh] overflow-y-auto sm:max-w-lg">
            <DialogHeader>
              <DialogTitle>우리 집 부위 목록</DialogTitle>
              <DialogDescription>
                닫으면 쓰던 하자 기록으로 돌아가요. 쓴 내용은 그대로예요.
              </DialogDescription>
            </DialogHeader>
            <RoomPartsCard
              roomId={room.id}
              canEdit={manageParts.canEdit}
              lockedReason={manageParts.lockedReason}
              bare
            />
            <div className="modal-footer">
              <Button
                type="button"
                variant="outline"
                onClick={() => setManaging(false)}
              >
                하자 기록으로 돌아가기
              </Button>
            </div>
          </DialogContent>
        </Dialog>
      )}
      {samePart.length > 0 && !prefill?.fromInspectionTitle && (
        // 입주 때 이미 있던 하자를 고치는 거면 그대로 등록하면 돼요(같은 부위로 이어져 퇴거 때 나란히 보여요)
        <p className="muted text-sm">
          입주 때 이 부위에{" "}
          {samePart
            .slice(0, 2)
            .map((i) => `「${i.title}」`)
            .join(", ")}
          {samePart.length > 2 ? ` 외 ${samePart.length - 2}건` : ""}이
          있었어요. 그 하자를 고치는 거면 이대로 등록하면 돼요.
        </p>
      )}
      <div className="field">
        <label htmlFor="title">기록 제목</label>
        <Input
          id="title"
          name="title"
          placeholder="예: 욕실 천장에 물 자국이 있어요"
          defaultValue={prefill?.title}
          maxLength={80}
          required
        />
      </div>
      <div className="field">
        <label htmlFor="description">상태 설명 · 선택</label>
        <Textarea
          id="description"
          name="description"
          placeholder="예: 지난주 비 온 뒤부터 천장 모서리에 손바닥만 한 물 자국이 생겼어요. 비가 오면 커져요."
          maxLength={2000}
        />
      </div>
      <PhotoField
        label="수리 전 사진"
        required
        photos={photos}
        onChange={setPhotos}
        onError={setError}
        requiredMessage={BEFORE_PHOTO_REQUIRED}
      />
      <Fold title="원인을 알면 남기기 · 선택">
        <div className="space-y-3">
          <p className="muted text-sm">
            아는 대로 남기면 수리비를 나눌 때 근거가 돼요.
          </p>
          <div className="field">
            <label>근거 종류</label>
            <Choice
              label="근거 종류"
              value={basis}
              values={BASES}
              onChange={setBasis}
            />
          </div>
          <div className="field">
            <label htmlFor="cause">원인 설명</label>
            <Textarea
              id="cause"
              name="cause"
              placeholder="예: 윗집 욕실 배관에서 물이 새는 것 같아요."
              maxLength={2000}
            />
          </div>
        </div>
      </Fold>
    </FormDialog>
  )
}
