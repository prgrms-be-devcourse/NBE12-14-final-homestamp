import { useState } from "react"
import { Input } from "@/components/ui/input"
import { Textarea } from "@/components/ui/textarea"
import { Choice } from "@/components/common/blocks"
import { Fold } from "@/components/common/fold"
import { Notice } from "@/components/common/notice"
import { FormDialog } from "@/components/common/form-dialog"
import { PartField } from "@/components/common/part-field"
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
export function RepairCreateForm({
  room,
  accountId,
  prefill,
  moveInItems = [],
  onManageParts,
  onCreated,
  onCancel,
}: {
  room: Room
  accountId?: string
  prefill?: RepairPrefill
  // 이 호실의 입주 점검 항목. 고른 부위와 같은 항목을 "입주 때 이 부위에 …"로 보여 줘요
  moveInItems?: Inspection[]
  // 창을 닫고 홈의 부위 목록으로 가요(부위를 더하거나 숨길 때)
  onManageParts?: () => void
  onCreated: (repairId: string, causeError?: string) => void
  onCancel: () => void
}) {
  const api = useApi()
  // 부위 칸이 넘긴 부위만 둬요. 이전 수리 건의 부위 ID는 부위 칸이 고를 수 있는지 본 뒤에 넘겨요(#402)
  const [part, setPart] = useState<RoomPart>()
  const [photos, setPhotos] = useState<string[]>([])
  const [basis, setBasis] = useState(BASES[0])
  const [error, setError] = useState("")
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
          setError(ZONE_PART_ERROR)
          return
        }
        if (!photos.length) {
          setError("수리 전 사진을 1장 이상 첨부해 주세요.")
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
        onChange={setPart}
        defaultPart={
          prefill
            ? { ...splitPartLabel(prefill.zone), id: prefill.roomPartId }
            : { zone: "욕실", name: "천장" }
        }
      />
      {onManageParts && (
        <button
          type="button"
          className="-mt-2 self-start text-[13px] text-brand underline-offset-2 hover:underline"
          onClick={onManageParts}
        >
          부위 목록 관리로 가기
        </button>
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
        <small className="text-[13px] text-sub">
          언제부터, 얼마나 큰지, 어떨 때 심해지는지 적으면 상대가 바로 알아봐요.
        </small>
      </div>
      <PhotoField
        label="수리 전 사진"
        required
        photos={photos}
        onChange={setPhotos}
        onError={setError}
      />
      <Fold title="원인을 알면 남기기 · 선택">
        <div className="space-y-3">
          <p className="muted text-sm">
            왜 생겼는지 아는 대로 남겨 두면 나중에 수리비를 나눌 때 근거가 돼요.
            HomeStamp는 원인을 판정하지 않아요.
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
