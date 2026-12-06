import {
  erasePhotoRequest,
  notInSpec,
  photoIdIn,
  post,
  type RecordRequest,
} from "@/api/records"
import type { PhotoAction } from "@/api/actions"
import { isRecordPhotoKey } from "@/api/http-repair-view"
import { endpoints } from "@/api/endpoints"
import { useImperativeHandle, useState, type Ref } from "react"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Textarea } from "@/components/ui/textarea"
import { ActionDialog } from "@/components/common/action-dialog"
import { PartField } from "@/components/common/part-field"
import { partLabel, splitPartLabel, type RoomPart } from "@/lib/room-parts"
import { tryOn } from "@/lib/try-on"
import { useSubmitKey } from "@/lib/use-submit-key"
import { CorrectionPanel } from "@/components/common/correction-box"
import { SentLine } from "@/components/common/sent-line"
import {
  other,
  type FactCorrection,
  type PhotoMask,
  type Repair,
  type Role,
} from "@/data/demo"
import { showUnavailable } from "@/lib/photos"
import {
  acceptAllCorrections,
  answerCorrection,
  isHidden,
  repairStamped,
  resubmitRepairCorrection,
  requestRepairEdits,
  togglePhoto,
  toggleWrongPhoto,
  withdrawCorrection,
} from "@/lib/repair-rules"
import { pendingValue } from "@/lib/corrections"
import {
  acceptAllRequest,
  editRequest,
  selectedRepairPartId,
  respondRequest,
  resubmitRequest,
} from "@/features/repair/correction-requests"
import { versionOf } from "@/lib/versions"
import type { RepairCommand } from "@/features/repair/use-repair-case"
import type { CorrectionAction } from "@/api/actions"
import { sideText } from "@/lib/words"
import { Fold } from "@/components/common/fold"
import { MaskedPhotoNotes, PhotoManageList } from "@/features/photo/photo-masks"
import { maskOf, objectToMask } from "@/lib/photo-privacy"
import { Image as ImageIcon } from "lucide-react"
import { PhotoField } from "@/components/common/photo-field"
import { FormDialog } from "@/components/common/form-dialog"
import { Dialog, DialogContent } from "@/components/ui/dialog"

// request는 06 4장의 주소(api/records), text·update는 목업이 서버 대신 쓰는 값이에요
type OnAction = (
  request: RecordRequest,
  text: string,
  update: (r: Repair) => void,
) => Promise<boolean> | void

// 수리 건의 고치기(제목·설명·부위)와 사진 추가 창. 버튼은 상세 화면의 행동 영역에 하나씩만 두고 여기서는 창과 확인 대기 요약만 그려요.
const ADD_PHOTO_REQUIRED = "사진을 1장 이상 첨부해 주세요."

export interface RepairCorrectionsHandle {
  openEdit: () => void
  openPhotos: () => void
}
export function RepairCorrections({
  r,
  role,
  readOnly,
  guest,
  onAction,
  onCommand,
  correctionActionsOf,
  ref,
}: {
  r: Repair
  room?: unknown
  role: Role
  readOnly: boolean
  guest?: boolean
  onAction: OnAction
  // 수리 건 API로 보내는 행동(사진 추가)
  onCommand: (call: RepairCommand) => Promise<string | undefined>
  // 고친 내용마다 서버가 준 지금 누를 수 있는 행동(availableActions)
  correctionActionsOf: (
    c: FactCorrection<string | number>,
    list: readonly FactCorrection<string | number>[],
  ) => readonly CorrectionAction[]
  ref?: Ref<RepairCorrectionsHandle>
}) {
  const [mode, setMode] = useState<"edit" | "photos" | null>(null)
  const [photos, setPhotos] = useState<string[]>([])
  const [error, setError] = useState("")
  const [photoError, setPhotoError] = useState("")
  const [sendingPhotos, setSendingPhotos] = useState(false)
  // 사진 추가 창의 키. 창을 열 때마다 새로 받아요(창이 닫혀도 이 부품은 남아 있어서)
  const photoKey = useSubmitKey()
  const [pickedPart, setPickedPart] = useState<RoomPart>()
  const run = (
    request: RecordRequest,
    text: string,
    update: (x: Repair) => void,
  ) => {
    const e = tryOn(r, update)
    if (e) {
      setError(e)
      return e
    }
    setError("")
    onAction(request, text, update)
  }
  const list = r.corrections || []
  const shownZone = String(pendingValue(list, "부위") ?? r.zone)
  const shownPartId = selectedRepairPartId(r, list)
  const openEdit = () => {
    setError("")
    setPickedPart(undefined)
    setMode("edit")
  }
  const openPhotos = () => {
    photoKey.renew()
    setPhotos([])
    setPhotoError("")
    setMode("photos")
  }
  useImperativeHandle(ref, () => ({ openEdit, openPhotos }))
  const them = other(role)
  // 도장 전이면 바로 고쳐지고, 도장 뒤면 상대 확인을 받아요(상태와 규칙 G).
  const stamped = repairStamped(r)
  const afterConfirm =
    r.ack === "확인됨" || (r.status === "처리 완료" && !r.soloClosed)
  const summary = (
    <CorrectionPanel
      list={list}
      stageOf={(c) => r.waits?.[`fix:${c.id}`]}
      role={role}
      guest={guest}
      readOnly={readOnly}
      actionsOf={(c) => correctionActionsOf(c, list)}
      onRespond={(c, answer, reason) =>
        answer === "ACK"
          ? run(
              respondRequest(c.id, "ACK", versionOf(r)),
              `고친 내용 확인(${c.field}) · 본 모습 ${versionOf(r)}번`,
              (x) => answerCorrection(x, role, c.id, true),
            )
          : run(
              respondRequest(c.id, answer, versionOf(r), reason),
              `고친 내용 ${answer === "NEED_MORE" ? "보충 요청" : "이견"}(${c.field}) · ${reason}`,
              (x) =>
                answerCorrection(
                  x,
                  role,
                  c.id,
                  false,
                  reason,
                  answer === "NEED_MORE" ? "보류" : "이견",
                ),
            )
      }
      onResubmit={(c, data) =>
        run(
          resubmitRequest(c.id, data),
          `고친 내용 사진 더해서 다시 요청(${c.field})${data.text ? ` · ${data.text}` : ""}${data.photos.length ? ` · 사진 ${data.photos.length}장` : ""}`,
          (x) => resubmitRepairCorrection(x, role, c.id, data),
        )
      }
      onWithdraw={(c) =>
        run(
          post(endpoints.correctionAction(c.id, "withdraw")),
          `고친 내용 거둠(${c.field})`,
          (x) => withdrawCorrection(x, role, c.id),
        )
      }
      onAcceptAll={() =>
        run(
          acceptAllRequest(r.id, list, role, versionOf(r)),
          "고친 내용 모두 확인",
          (x) => acceptAllCorrections(x, role),
        )
      }
    />
  )
  return (
    <>
      {summary}
      {/* 내가 고친 내용의 확인 요청 통지 상태(NOTI-4a). 고친 내용 요청은 기록(수리 건)을 가리켜요(05 response_request) */}
      <SentLine
        kind="CORRECTION_CONFIRM"
        target={{ kind: "REPAIR_CASE", id: r.id }}
      />
      {error && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}
      <ActionDialog
        open={mode === "edit"}
        title="고치기"
        description="바꿀 칸만 고쳐 주세요. 사진은 [사진 추가]로 더하고, 수리비 부담은 수리비 카드의 새 제안으로 바꿔요."
        submitLabel={stamped ? "확인 요청" : "고치기"}
        onClose={() => setMode(null)}
        onSubmit={async (f) => {
          const next = {
            title: String(f.get("title") || ""),
            description: String(f.get("description") || ""),
            zone: pickedPart ? partLabel(pickedPart) : shownZone,
            roomPartId: pickedPart?.id,
          }
          const reason = String(f.get("reason") || "")
          const request = editRequest(r, list, next, reason)
          const label = stamped ? "고친 내용 남김 · 상대 확인 전" : "고쳤어요"
          if (!r.serverPhotos) {
            return run(request, label, (x) => {
              requestRepairEdits(x, role, next, reason)
            })
          }
          if ((await onAction(request, label, () => {})) === false)
            return "고친 내용을 저장하지 못했어요. 다시 시도해 주세요."
        }}
      >
        <div className="field">
          <label htmlFor="fix-title">제목 · 필수</label>
          <Input
            id="fix-title"
            name="title"
            maxLength={80}
            defaultValue={String(pendingValue(list, "제목") ?? r.title)}
            required
          />
        </div>
        <div className="field">
          <label htmlFor="fix-desc">설명</label>
          <Textarea
            id="fix-desc"
            name="description"
            defaultValue={String(pendingValue(list, "설명") ?? r.description)}
            maxLength={2000}
          />
        </div>
        {mode === "edit" && r.roomPartId && (
          <PartField
            roomId={r.roomId}
            value={pickedPart?.id ?? ""}
            onChange={setPickedPart}
            defaultPart={{ ...splitPartLabel(shownZone), id: shownPartId }}
          />
        )}
        <div className="field">
          <label htmlFor="fix-reason">
            왜 바꾸나요{stamped ? " · 필수" : " · 선택"}
          </label>
          <Textarea
            id="fix-reason"
            name="reason"
            required={stamped}
            placeholder="예: 다시 보니 천장이 아니라 벽 위쪽에서 새고 있었어요."
          />
        </div>
        {list.some((c) => c.status === "확인 대기") && (
          <p className="fix-note">확인을 기다리는 고친 내용이 채워져 있어요.</p>
        )}
        <p className="fix-notice">
          {stamped
            ? `고친 내용을 남겨요. ${sideText(them)}이 확인하면 바뀌어요.`
            : `${sideText(them)}이 아직 확인하기 전이라 바로 고쳐져요.`}
        </p>
      </ActionDialog>
      {/* 사진 추가는 다른 사진 창(수리 후 사진 기록)과 같은 틀(FormDialog)이에요. 오류를 이 창이 들고 있어야
          사진을 고르는 순간 "1장 이상" 안내만 지울 수 있어요(#909 리뷰). 개인정보 확인·주민등록번호 확인은 FormDialog가 해요 */}
      <Dialog
        open={mode === "photos"}
        onOpenChange={(open) => !open && setMode(null)}
      >
        <DialogContent className="app-dialog">
          <FormDialog
            title="사진 추가"
            description="사진은 더하기만 해요. 잘못 올린 사진에는 ‘잘못 올린 사진’ 표시를 붙여요."
            submitLabel={sendingPhotos ? "올리는 중" : "사진 추가"}
            submitDisabled={sendingPhotos}
            error={photoError}
            onError={setPhotoError}
            onCancel={() => setMode(null)}
            onSubmit={() => {
              if (sendingPhotos) return
              // 다른 사진 칸처럼 보내기 전에 1장 이상인지 봐요(빈 요청을 서버로 보내지 않아요)
              if (!photos.length) {
                setPhotoError(ADD_PHOTO_REQUIRED)
                return
              }
              setSendingPhotos(true)
              // 사진 추가는 수리 건 API로 보내요(POST /repair-cases/{id}/photos)
              return onCommand((api, sess) =>
                api.addPhotos(sess, r.id, { photos }, photoKey.key),
              )
                .then((e) => {
                  if (e) setPhotoError(e)
                  else setMode(null)
                })
                .finally(() => setSendingPhotos(false))
            }}
          >
            <PhotoField
              label="사진"
              required
              photos={photos}
              onChange={setPhotos}
              onError={setPhotoError}
              requiredMessage={ADD_PHOTO_REQUIRED}
            />
            {afterConfirm && (
              <p className="fix-notice">
                상대가 확인한 뒤라 ‘확인 뒤 추가’로 표시돼요.
              </p>
            )}
          </FormDialog>
        </DialogContent>
      </Dialog>
    </>
  )
}

export function WrongPhotos({
  photos,
  masks,
}: {
  photos: string[]
  masks?: (PhotoMask | undefined)[]
}) {
  if (!photos.length) return null
  return (
    <div className="mt-2">
      <small className="muted block">
        잘못 올린 사진 표시 · {photos.length}장
      </small>
      <div className="flex flex-wrap gap-2 mt-1">
        {photos.map((src, n) =>
          masks?.[n] ? (
            <span
              key={n}
              className="photo-masked masked-note-thumb"
              title="개인정보 이유로 가림"
            >
              <img
                src={src}
                alt=""
                loading="lazy"
                decoding="async"
                onError={showUnavailable}
              />
              <span className="sr-only">
                잘못 올린 사진 {n + 1} · 개인정보 이유로 가림
              </span>
            </span>
          ) : (
            <img
              key={n}
              src={src}
              loading="lazy"
              decoding="async"
              onError={showUnavailable}
              alt={`잘못 올린 사진 ${n + 1}`}
              className="h-12 w-12 rounded object-cover opacity-40"
            />
          ),
        )}
      </div>
    </div>
  )
}

/* ── 개인정보 이유로 가린 사진(팀 회의 결정: 삭제 없음, 흐리게 가리고 상대는 이견) ── */
// 가린 사진 목록(누가·언제·이견)
export function RepairMaskedNotes({
  r,
  role,
  readOnly,
  onAction,
}: {
  r: Repair
  role: Role
  readOnly?: boolean
  onAction: OnAction
}) {
  const items = (r.privacyMasks || []).map((m) => {
    if (m.key.startsWith("b:")) {
      const n = Number(m.key.slice(2))
      return { mask: m, src: r.photos[n], label: `수리 전 사진 ${n + 1}` }
    }
    const [, id, i] = m.key.split(":")
    const a = r.afterRecords?.find((x) => x.id === id)
    return {
      mask: m,
      src: a?.photos[Number(i)],
      label: `${a?.title ?? "수리 후"} 사진 ${Number(i) + 1}`,
    }
  })
  return (
    <MaskedPhotoNotes
      items={items}
      role={role}
      readOnly={readOnly}
      onObject={(key, reason) => {
        const label = items.find((it) => it.mask.key === key)?.label ?? "사진"
        const update = (x: Repair) => objectToMask(x, key, role, reason)
        const e = tryOn(r, update)
        if (e) return e
        onAction(
          notInSpec("가린 사진에 이견 달기"),
          `가린 사진에 이견 · ${label}`,
          update,
        )
      }}
    />
  )
}
export function PhotoVisibility({
  r,
  role,
  onAction,
  open = false,
  readOnly = false,
}: {
  r: Repair
  role: Role
  onAction: OnAction
  // true면 Fold로 한 번 더 접지 않고 사진 관리 목록을 바로 펼쳐 보여요
  open?: boolean
  readOnly?: boolean
}) {
  // HTTP: 서버가 준 사진이면 내 사진·버튼을 서버 값(PhotoCard의 uploadedBy·availableActions)으로 정해요(06 4-5, #543).
  // 목업에는 serverPhotos가 없어 기록한 쪽이 수리 전 사진을 모두 관리해요
  const server = r.serverPhotos
  const mine = (key: string) =>
    server ? Boolean(server[key]?.mine) : r.author === role
  // 기록 사진(원인 설명·진행 상황·고친 내용·지불, r:…)은 지우기만 해요(링크 숨김·잘못 올림 표시는 수리 전·후 사진만, #970)
  const can = (key: string, action: PhotoAction) =>
    (!readOnly || action === "erase") &&
    (!isRecordPhotoKey(key) || action === "erase") &&
    (!server || Boolean(server[key]?.availableActions.includes(action)))
  const items: {
    key: string
    src: string
    label: string
    // 기록 사진(r:…): 보조 줄(날짜·기록 내용)과 화면 낭독·확인 창용 전체 이름
    context?: string
    fullLabel?: string
  }[] = []
  r.photos.forEach((src, i) => {
    const key = `b:${i}`
    if (mine(key)) items.push({ key, src, label: `수리 전 ${i + 1}` })
  })
  if (server) {
    r.afterPhotos?.forEach((src, i) => {
      if (mine(`a:${i}`))
        items.push({ key: `a:${i}`, src, label: `수리 후 ${i + 1}` })
    })
    // 수리 전·후 밖의 내 기록 사진. 서버가 지우기를 준 것만 보여요(PHO-5, #970)
    Object.entries(server).forEach(([key, p]) => {
      if (isRecordPhotoKey(key) && p.mine && p.src && can(key, "erase"))
        items.push({
          key,
          src: p.src,
          label: p.label ?? "기록 사진",
          context: p.note,
          fullLabel: p.fullLabel,
        })
    })
  } else
    r.afterRecords
      ?.filter((a) => a.by === role)
      .forEach((a) =>
        a.photos.forEach((src, i) =>
          items.push({
            key: `a:${a.id}:${i}`,
            src,
            label: `${a.title} ${i + 1}`,
          }),
        ),
      )
  const labelOf = (keys: string[]) =>
    keys
      .map((k) => {
        const it = items.find((x) => x.key === k)
        return it?.fullLabel ?? it?.label
      })
      .join(", ")
  const visibleItems = readOnly
    ? items.filter((it) => can(it.key, "erase"))
    : items
  if (readOnly && !visibleItems.length) return null
  const content = (
    <>
      {!readOnly && r.hidden && (
        <div className="info-box mt-2">
          <p>이전 방식으로 이 건의 사진 전체가 링크에서 숨겨져 있어요.</p>
          {r.author === role && (
            <Button
              size="sm"
              variant="outline"
              onClick={() =>
                onAction(
                  items.map((it) =>
                    post(
                      endpoints.photoAction(
                        photoIdIn(r, it.key),
                        "show-on-link",
                      ),
                    ),
                  ),
                  "링크 사진 전체 숨김 해제",
                  (x) => {
                    x.hidden = false
                  },
                )
              }
            >
              전체 숨김 해제
            </Button>
          )}
        </div>
      )}
      {visibleItems.length ? (
        <div className="mt-2">
          <PhotoManageList
            items={visibleItems.map((it) => {
              const b = it.key.startsWith("b:") ? Number(it.key.slice(2)) : -1
              const wrong =
                b >= 0
                  ? Boolean(r.wrongPhotos?.includes(b))
                  : Boolean(server?.[it.key]?.wrong)
              const linkAction = isHidden(r, it.key)
                ? "show-on-link"
                : "hide-on-link"
              return {
                ...it,
                canWrong:
                  server || b >= 0
                    ? can(it.key, wrong ? "unmark-wrong" : "mark-wrong")
                    : false,
                canErase: can(it.key, "erase"),
                wrong,
                masked: Boolean(maskOf(r, it.key)),
                note: [
                  it.context,
                  server?.[it.key]?.redacted && "가린 사본",
                  isHidden(r, it.key) && "링크에서 숨김",
                ]
                  .filter(Boolean)
                  .join(" · "),
                extra:
                  maskOf(r, it.key) || !can(it.key, linkAction) ? undefined : (
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={() =>
                        onAction(
                          post(
                            endpoints.photoAction(
                              photoIdIn(r, it.key),
                              linkAction,
                            ),
                          ),
                          `사진 ${isHidden(r, it.key) ? "링크 공개" : "링크에서 숨김"} · ${it.label}`,
                          (x) => togglePhoto(x, it.key),
                        )
                      }
                    >
                      {linkAction === "show-on-link"
                        ? "다시 공개"
                        : "링크에서 숨김"}
                    </Button>
                  ),
              }
            })}
            onWrong={
              readOnly ||
              !visibleItems.some(
                (it) =>
                  can(it.key, "mark-wrong") || can(it.key, "unmark-wrong"),
              )
                ? undefined
                : async (keys, mark) => {
                    const update = (x: Repair) =>
                      keys.forEach((k) =>
                        toggleWrongPhoto(x, role, Number(k.slice(2))),
                      )
                    const e = server ? undefined : tryOn(r, update)
                    if (e) return e
                    const ok = await onAction(
                      keys.map((k) =>
                        post(
                          endpoints.photoAction(
                            photoIdIn(r, k),
                            mark ? "mark-wrong" : "unmark-wrong",
                          ),
                        ),
                      ),
                      `${mark ? "잘못 올린 사진 표시" : "잘못 올린 사진 표시 떼기"} · ${labelOf(keys)}`,
                      server ? () => {} : update,
                    )
                    if (ok === false) return "사진 표시를 바꾸지 못했어요."
                  }
            }
            allowRedaction={Boolean(server)}
            onErase={async (keys, redacted) => {
              const ok = await onAction(
                keys.map((k) => erasePhotoRequest(photoIdIn(r, k), redacted)),
                `개인정보 사진 지우기 · ${labelOf(keys)}`,
                () => {},
              )
              if (ok === false)
                return "사진을 지우지 못했어요. 다시 시도해 주세요."
            }}
          />
        </div>
      ) : (
        <p className="muted mt-2">내가 올린 사진이 없어요.</p>
      )}
    </>
  )
  if (open)
    return (
      <section aria-label="내 사진 관리" className="rounded-xl bg-soft p-4">
        <div className="flex items-center gap-2 text-sm font-bold text-ink">
          <ImageIcon size={16} aria-hidden />
          <span>내 사진 관리</span>
        </div>
        {content}
      </section>
    )
  return (
    <Fold title="내 사진 관리" icon={<ImageIcon size={16} />}>
      {content}
    </Fold>
  )
}
