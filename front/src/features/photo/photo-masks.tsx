import { useId, useState, type ReactNode } from "react"
import { EyeOff, Trash2 } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Checkbox } from "@/components/ui/checkbox"
import { Textarea } from "@/components/ui/textarea"
import { Input } from "@/components/ui/input"
import { ActionDialog } from "@/components/common/action-dialog"
import { readPhotos } from "@/lib/photos"
import type { PhotoMask, Role } from "@/data/demo"
import { maskLabel } from "@/lib/photo-privacy"
import { sideText } from "@/lib/words"

export interface ManagedPhoto {
  key: string
  src: string
  label: string
  wrong?: boolean
  canWrong?: boolean
  // 서버가 이 사진에 지우기(erase)를 줬는지(06 4-5 PHO-5). onErase가 있을 때만 봐요
  canErase?: boolean
  masked?: boolean
  note?: string
  extra?: ReactNode
}

// 사진 관리: 체크박스로 여러 장을 골라 [잘못 올린 사진 표시 / 표시 떼기]·[지우기]를 한 번에 해요.
// onErase는 개인정보 사진 지우기(PHO-5)로 서버가 지우기를 준 사진만 지우고, 지우기 전에 되돌릴 수 없다고 한 번 더 물어요(08 5-4).
// 이전 기록의 가린 사진은 고를 수 없어요.
export function PhotoManageList({
  items,
  onWrong,
  onMask,
  onErase,
  allowRedaction = false,
}: {
  items: ManagedPhoto[]
  onWrong?: (
    keys: string[],
    mark: boolean,
  ) => string | void | Promise<string | void>
  onMask?: (keys: string[]) => string | void
  onErase?: (
    keys: string[],
    redacted?: string,
  ) => string | void | Promise<string | void>
  allowRedaction?: boolean
}) {
  const [picked, setPicked] = useState<string[]>([])
  const [confirm, setConfirm] = useState(false)
  const [error, setError] = useState("")
  const eraseHintId = useId()
  const sel = items.filter((it) => picked.includes(it.key) && !it.masked)
  const wrongable = sel.filter((it) => it.canWrong)
  const erasable = sel.filter((it) => it.canErase)
  // 고른 사진 중 표시 안 된 게 하나라도 있으면 '표시', 모두 표시돼 있으면 '표시 떼기'
  const mark = wrongable.some((it) => !it.wrong)
  const selectable = items.filter((it) => !it.masked)
  const showErase = onErase && selectable.some((it) => it.canErase)
  const all =
    selectable.length > 0 && selectable.every((it) => picked.includes(it.key))
  const [busy, setBusy] = useState(false)
  const done = async (result: string | void | Promise<string | void>) => {
    const e = await result
    if (e) {
      setError(e)
      return e
    }
    setError("")
    setPicked([])
  }
  const toggle = (key: string, on: boolean) =>
    setPicked((p) => (on ? [...p, key] : p.filter((k) => k !== key)))
  return (
    <div className="photo-manage">
      <div className="photo-manage-bar">
        <label className="photo-manage-all">
          <Checkbox
            checked={all}
            disabled={!selectable.length}
            onCheckedChange={(v) =>
              setPicked(v ? selectable.map((it) => it.key) : [])
            }
          />
          전체 선택
        </label>
        <span className="muted text-sm">
          {sel.length ? `${sel.length}장 선택` : "사진을 골라 주세요"}
        </span>
        <div className="actions">
          {onWrong && items.some((it) => it.canWrong) && (
            <Button
              size="sm"
              variant="outline"
              disabled={busy || !wrongable.length}
              onClick={async () => {
                setBusy(true)
                try {
                  await done(
                    onWrong(
                      wrongable
                        .filter((it) => Boolean(it.wrong) !== mark)
                        .map((it) => it.key),
                      mark,
                    ),
                  )
                } finally {
                  setBusy(false)
                }
              }}
            >
              {mark || !wrongable.length ? "잘못 올린 사진 표시" : "표시 떼기"}
            </Button>
          )}
          {showErase && (
            <Button
              size="sm"
              variant="outline"
              disabled={busy || !erasable.length}
              aria-describedby={eraseHintId}
              onClick={() => setConfirm(true)}
            >
              <Trash2 />
              사진 지우기
            </Button>
          )}
          {!onErase && onMask && (
            <Button
              size="sm"
              variant="outline"
              disabled={!sel.length}
              onClick={() => setConfirm(true)}
            >
              <EyeOff />
              개인정보로 가리기
            </Button>
          )}
        </div>
        {showErase && (
          <p className="muted m-0 basis-full text-sm" id={eraseHintId}>
            개인정보가 포함된 사진만 지울 수 있어요.
          </p>
        )}
      </div>
      {/* 갤러리처럼 사진을 바둑판으로: 사진을 눌러 고르고, 아래에 '사진 1' 같은 이름과 표시를 붙여요 */}
      <div className="photo-manage-list photo-pick-grid">
        {[
          ...items.filter((it) => !it.masked),
          ...items.filter((it) => it.masked),
        ].map((it) => (
          <div
            className={`photo-pick${picked.includes(it.key) ? " is-picked" : ""}${it.masked ? " is-locked" : ""}`}
            key={it.key}
          >
            <label className="photo-pick-tile">
              <span
                className={`photo-pick-img${it.masked ? " photo-masked" : ""}`}
              >
                <img
                  src={it.src}
                  alt={it.masked ? "" : it.label}
                  className={it.wrong && !it.masked ? "opacity-40" : undefined}
                />
                {it.masked && (
                  <span className="photo-masked-label">
                    <EyeOff size={14} aria-hidden />
                    가림
                  </span>
                )}
              </span>
              <span className="photo-pick-check">
                <Checkbox
                  checked={picked.includes(it.key)}
                  disabled={it.masked}
                  onCheckedChange={(v) => toggle(it.key, Boolean(v))}
                  aria-label={`${it.label} 선택`}
                />
              </span>
            </label>
            <strong className="photo-pick-name">{it.label}</strong>
            {(it.masked || it.wrong || it.note) && (
              <span className="photo-pick-tags">
                {it.masked && <span>개인정보 이유로 가림</span>}
                {it.wrong && <span>잘못 올린 사진</span>}
                {it.note && <span>{it.note}</span>}
              </span>
            )}
            {it.extra && <div className="photo-pick-extra">{it.extra}</div>}
          </div>
        ))}
      </div>
      {error && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}
      {onErase ? (
        <ActionDialog
          open={confirm}
          title={
            erasable.length > 1
              ? `사진 ${erasable.length}장을 지울까요?`
              : "이 사진을 지울까요?"
          }
          description="사진 파일만 지워요. 되돌릴 수 없어요."
          submitLabel={
            erasable.length > 1 ? `${erasable.length}장 지우기` : "지우기"
          }
          onClose={() => setConfirm(false)}
          onSubmit={async (form) => {
            const keys = erasable.map((it) => it.key)
            if (!keys.length) return "지울 사진을 다시 골라 주세요."
            const file = form.get("redacted")
            let redacted: string | undefined
            if (
              allowRedaction &&
              keys.length === 1 &&
              file instanceof File &&
              file.name
            ) {
              try {
                const [photo] = await readPhotos([file])
                redacted = photo
              } catch (e) {
                return e instanceof Error
                  ? e.message
                  : "가린 사본을 읽지 못했어요."
              }
              if (!redacted) return "가린 사본을 읽지 못했어요."
            }
            return done(onErase(keys, redacted))
          }}
        >
          <p className="muted text-sm">
            {erasable.map((it) => it.label).join(", ")}
          </p>
          {allowRedaction && erasable.length === 1 && (
            <label className="field">
              <span>개인정보를 가린 사본 (선택)</span>
              <Input
                type="file"
                name="redacted"
                accept="image/jpeg,image/png,image/webp"
              />
              <small className="muted">
                가린 사본을 선택하면 사본으로 바꾸고 원본을 지워요.
              </small>
            </label>
          )}
          <p className="fix-notice">
            기록과 지운 흔적(지운 측·시각)은 남아요. 이미 내려받은 사본에는 남아
            있을 수 있어요.
          </p>
        </ActionDialog>
      ) : (
        onMask && (
          <ActionDialog
            open={confirm}
            title={`사진 ${sel.length}장을 개인정보 이유로 가릴까요?`}
            description="사진을 흐리게 가려요. 가린 표시와 시각이 남아요."
            submitLabel={`${sel.length}장 가리기`}
            onClose={() => setConfirm(false)}
            onSubmit={() => done(onMask(sel.map((it) => it.key)))}
          >
            <p className="muted text-sm">
              {sel.map((it) => it.label).join(", ")}
            </p>
            <p className="fix-notice">
              가린 사진은 다시 보이게 할 수 없어요. 상대는 가린 데에 이견을 남길
              수 있어요.
            </p>
          </ActionDialog>
        )
      )}
    </div>
  )
}

// 가린 사진 목록: 누가 언제 가렸는지와 상대의 이견을 나란히 보여 주고, 상대는 [이견 남기기]를 할 수 있어요.
export function MaskedPhotoNotes({
  items,
  role,
  readOnly,
  onObject,
}: {
  items: { mask: PhotoMask; src?: string; label: string }[]
  role: Role
  readOnly?: boolean
  onObject: (key: string, reason: string) => string | void
}) {
  const [target, setTarget] = useState<string | null>(null)
  if (!items.length) return null
  const picked = items.find((it) => it.mask.key === target)
  return (
    <div className="masked-notes">
      {items.map(({ mask, src, label }) => (
        <div className="masked-note" key={mask.key}>
          {src && (
            <span className="photo-masked masked-note-thumb" aria-hidden>
              <img src={src} alt="" />
            </span>
          )}
          <div className="min-w-0">
            <strong>
              <EyeOff size={14} aria-hidden />
              {label} · 개인정보 이유로 가림
            </strong>
            <small className="muted block">
              {sideText(mask.by)}이 가림 · {mask.at}
            </small>
            {mask.objections?.map((o, n) => (
              <div className="dispute-callout mt-2" key={n}>
                {sideText(o.by)} 이견 · {o.at}
                <br />
                {o.reason}
              </div>
            ))}
            {!readOnly && mask.by !== role && (
              <Button
                size="sm"
                variant="outline"
                className="mt-2"
                onClick={() => setTarget(mask.key)}
              >
                이견 남기기
              </Button>
            )}
          </div>
        </div>
      ))}
      <ActionDialog
        open={Boolean(picked)}
        title="가린 사진에 이견 남기기"
        description={
          picked
            ? `${picked.label} · ${maskLabel(picked.mask)}. 가린 사진은 다시 보이게 할 수 없지만, 이견은 가린 기록 옆에 나란히 남아요.`
            : ""
        }
        submitLabel="이견 남기기"
        onClose={() => setTarget(null)}
        onSubmit={(f) =>
          picked
            ? onObject(picked.mask.key, String(f.get("reason") || ""))
            : undefined
        }
      >
        <div className="field">
          <label htmlFor="mask-objection">이견 사유 · 필수</label>
          <Textarea
            id="mask-objection"
            name="reason"
            required
            placeholder="예: 가린 사진에 하자 부위가 찍혀 있었어요. 개인정보만 가린 사진을 다시 올려 주세요."
          />
        </div>
      </ActionDialog>
    </div>
  )
}
