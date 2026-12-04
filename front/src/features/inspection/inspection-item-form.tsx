import { useState } from "react"
import { Textarea } from "@/components/ui/textarea"
import { Checkbox } from "@/components/ui/checkbox"
import { Notice } from "@/components/common/notice"
import { FormDialog } from "@/components/common/form-dialog"
import { PartField } from "@/components/common/part-field"
import { PhotoField } from "@/components/common/photo-field"
import { inspectionIdIn, postWithPhotos, withKey } from "@/api/records"
import { useSubmitKey } from "@/lib/use-submit-key"
import { endpoints } from "@/api/endpoints"
import { uid, type Role, type Room } from "@/data/demo"
import { ensureAuthor } from "@/lib/inspection-rules"
import { isLateMoveInInspection } from "@/lib/workflows"
import { ZONE_PART_ERROR, type Commit } from "@/lib/record-commands"
import { partLabel, type RoomPart } from "@/lib/room-parts"

// 점검 항목 설명의 최대 길이(06 4-7, 백엔드 AddInspectionItemRequest)
const DESCRIPTION_MAX = 2000

// 점검 기록 남기기(S-14, INSP).
// 입주 점검: 하자가 없으면 '부위 사진'(상대 확인 없이 등록 시각만), 하자가 있으면 '하자 항목'.
// 퇴거 점검: 하자 항목만. 하자 항목만으로는 확인 요청이 가지 않아요(점검 전체의 '점검 확인 요청'으로만).
const PART_PHOTO_REQUIRED = "부위 사진을 한 장 이상 첨부해 주세요."

export function InspectionItemForm({
  kind,
  room,
  role,
  commit,
  onCancel,
}: {
  kind: "in" | "out"
  room: Room
  role: Role
  commit: Commit
  onCancel: () => void
}) {
  const roomId = room.id
  // 서버가 정해요: 버튼은 availableActions의 items로만 열리고(누구든 점검이 있는 동안, 06 4-7 INSP-1d·1e),
  // 항목은 부위 + 설명 + 사진이라 제목 칸이 없어요(03 H "항목")
  const [part, setPart] = useState<RoomPart>()
  const [photos, setPhotos] = useState<string[]>([])
  const [hasDefect, setHasDefect] = useState(false)
  const [error, setError] = useState("")
  // 사진 올리기 · 항목 저장을 기다리는 동안은 다시 보내지 않아요(같은 하자가 두 번 남지 않게, #405 리뷰).
  // 성공하면 App이 창을 닫고, 실패하면 쓴 내용을 그대로 두고 다시 보낼 수 있게 풀어요
  const [sending, setSending] = useState(false)
  // 이 창의 키. 부위 사진과 하자 항목은 다른 행동이라 키 끝을 달리해요(같은 키면 서버가 앞 행동의 결과를 돌려줘서)
  const { key } = useSubmitKey()
  const send: Commit = (...args) => {
    const saved = commit(...args)
    if (!saved) return
    setSending(true)
    void saved.then(
      (ok) => {
        if (!ok) setSending(false)
      },
      () => setSending(false),
    )
    return saved
  }
  // 입주 점검에서 하자를 고르지 않으면 부위 사진으로 남겨요
  const basicPhotoMode = kind === "in" && !hasDefect
  const partField = (
    <PartField
      roomId={roomId}
      value={part?.id ?? ""}
      pickPart={kind !== "in"}
      onChange={setPart}
    />
  )
  const photoField = (
    <PhotoField
      label="사진 기록"
      required={basicPhotoMode}
      photos={photos}
      onChange={setPhotos}
      onError={setError}
      requiredMessage={PART_PHOTO_REQUIRED}
    />
  )
  const submit = (text: (name: string) => string) => {
    if (sending) return
    if (!part) {
      setError(ZONE_PART_ERROR)
      return
    }
    // 부위는 roomPartId로 보내고(06 4-7), 화면 글자는 그 부위에서 만들어요
    const roomPartId = part.id
    const where = partLabel(part)
    if (basicPhotoMode) {
      if (!photos.length) {
        setError(PART_PHOTO_REQUIRED)
        return
      }
      const title = text("title") || where + " 입주 부위 사진"
      // 서버 본문은 {roomPartId, description(메모, 선택), uploadTickets 1~10}(06 4-7 part-photos). 누구든 점검이 있는 동안 남겨요
      return send(
        withKey(
          postWithPhotos(
            endpoints.inspectionAction(
              inspectionIdIn(room, "in"),
              "part-photos",
            ),
            { roomPartId, description: text("photoMemo") || undefined },
            photos,
          ),
          `${key}-p`,
        ),
        "입주 부위 사진 · " + title + " 등록",
        (d) => {
          ensureAuthor(
            d.rooms.find((r) => r.id === roomId)!,
            "in",
            role,
            true,
          )
          d.partPhotos.push({
            id: uid(),
            roomId,
            kind: "in",
            roomPartId,
            zone: where,
            title,
            description: text("photoMemo"),
            photos: [...photos],
            author: role,
            recordedAt: new Date().toLocaleString("ko-KR"),
            late: isLateMoveInInspection(room),
          })
        },
        roomId,
        role,
      )
    }
    const inspectionId = uid()
    // 서버 본문은 {roomPartId, description, uploadTickets}(06 4-7). 사진 메모는 설명 뒤에 붙여요
    const description =
      text("description") +
      (text("photoMemo") ? "\n\n사진 메모: " + text("photoMemo") : "")
    // 서버 설명은 2,000자까지예요(AddInspectionItemRequest). 사진 메모를 붙여 넘으면 보내기 전에 알려요
    if (description.trim().length > DESCRIPTION_MAX) {
      setError(
        `상태 설명과 사진 메모를 합쳐 ${DESCRIPTION_MAX.toLocaleString()}자까지 적을 수 있어요.`,
      )
      return
    }
    const title = text("title") || where
    return send(
      withKey(
        postWithPhotos(
          endpoints.inspectionAction(inspectionIdIn(room, kind), "items"),
          { roomPartId, description },
          photos,
        ),
        `${key}-i`,
      ),
      `${kind === "in" ? "입주" : "퇴거"} 점검 · ${title} 등록${room.connection === "연결 전" ? " · 혼자 남긴 기록(상대 확인 없음)" : ""}`,
      (d) => {
        ensureAuthor(
          d.rooms.find((r) => r.id === roomId)!,
          kind,
          role,
          false,
        )
        d.inspections.push({
          id: inspectionId,
          roomId,
          kind,
          title,
          description,
          roomPartId,
          zone: where,
          photos,
          ack: "확인 대기",
          author: role,
          art: "wall",
          late: kind === "in" && isLateMoveInInspection(room),
          afterEnd: room.status === "거주 종료",
          solo: room.connection === "연결 전",
          publication: "draft",
        })
      },
      roomId,
      role,
    )
  }
  return (
    <FormDialog
      title={kind === "in" ? "입주 당시 기록 남기기" : "퇴거 점검 기록"}
      description={
        basicPhotoMode
          ? "입주 당시 부위 사진을 남기고, 퇴거할 때 같은 부위와 비교해요."
          : undefined
      }
      error={error}
      onError={setError}
      onCancel={onCancel}
      onSubmit={submit}
      submitDisabled={sending}
    >
      {kind === "in" ? (
        <>
          {partField}
          {isLateMoveInInspection(room) && (
            <Notice>
              입주 후 등록 · 입주일({room.since}) 이후 기록이라 당시 상태와 다를
              수 있어요.
            </Notice>
          )}
          {photoField}
          <div className="field">
            <label htmlFor="photo-memo">사진 메모 · 선택</label>
            <Textarea
              id="photo-memo"
              name="photoMemo"
              maxLength={2000}
              placeholder="사진과 함께 남길 내용이 있으면 적어 주세요."
            />
          </div>
          <label className="consent">
            <Checkbox
              checked={hasDefect}
              onCheckedChange={(checked) => {
                setHasDefect(Boolean(checked))
                setError("")
              }}
            />
            입주 당시 발견한 하자가 있어요
          </label>
          {hasDefect ? (
            <>
              <div className="field">
                {/* 서버가 비어 있으면 받지 않아요(06 4-7 items description 필수, @NotBlank) */}
                <label htmlFor="description">상태 설명 · 필수</label>
                <Textarea
                  id="description"
                  name="description"
                  placeholder="입주 당시 발견한 하자를 구체적으로 남겨 주세요."
                  maxLength={2000}
                  required
                />
              </div>
              <p className="muted">
                ‘점검 확인 요청’을 누르면 상대에게 보여요.
              </p>
            </>
          ) : (
            <p className="muted">부위 사진으로 저장해요 · 상대 확인 없음</p>
          )}
        </>
      ) : (
        <>
          {partField}
          <div className="field">
            {/* 서버가 비어 있으면 받지 않아요(06 4-7 items description 필수, @NotBlank) */}
            <label htmlFor="description">상태 설명 · 필수</label>
            <Textarea
              id="description"
              name="description"
              placeholder="직접 확인한 상태를 구체적으로 남겨 주세요."
              maxLength={2000}
              required
            />
          </div>
          {photoField}
        </>
      )}
    </FormDialog>
  )
}
