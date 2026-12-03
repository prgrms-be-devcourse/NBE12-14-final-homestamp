import { useEffect, useState } from "react"
import { Loader2 } from "lucide-react"
import { errorMessage } from "@/api/errors"
import {
  RESUME_PREVIEW_CHANGED,
  RESUME_SETTLED_TEXT,
  resumePreviewLine,
  STOP_SHARING_TEXT,
  type ResumeSharingPreview,
} from "@/api/sharing"
import { ActionDialog } from "@/components/common/action-dialog"
import { Panel } from "@/components/common/blocks"
import { ConsentList } from "@/components/common/consent-list"
import { Button } from "@/components/ui/button"
import {
  SHARED_ITEMS,
  SHARE_PERIOD,
  SHARE_PURPOSE,
  SHARE_STOP_ROW,
} from "@/lib/share-consent"

export const RESUME_FAILED =
  "다시 공유하지 못했어요. 잠시 뒤 다시 시도해 주세요."
export const STOP_FAILED =
  "공유를 그만두지 못했어요. 잠시 뒤 다시 시도해 주세요."
export const RECONSENT_FAILED =
  "동의를 저장하지 못했어요. 화면을 다시 불러온 뒤 다시 시도해 주세요."
// 바뀐 문구로 다시 동의(03 6-2 "문구가 바뀌면 그 호실 기록에서 다시 동의", CONS-2c). 다시 공유와 달리 그만둔 적이 없어
// "그만둔 동안 남긴 기록도 보여요"는 넣지 않아요(03 6-2 다시 공유 문구)
export const RECONSENT_INTRO =
  "기록 공유 동의 문구가 바뀌었어요. 함께 보는 것에 지불·수리비 제안·정산 같은 돈 기록과 그 증빙 사진을 분명히 적었어요. 바뀐 문구를 보고 다시 동의해 주세요."
export const RECONSENT_DECLINE =
  "전에 한 동의가 그대로 남고 이 안내가 계속 보여요"

type Preview =
  | { state: "loading" }
  | { state: "ready"; preview: ResumeSharingPreview }
  | { state: "failed"; message: string }

// S-09 공유 그만두기·다시 공유하기(06 4-3 stop-sharing·resume-sharing, CONS-3, 03 B·6-2, #314).
// 버튼은 서버 availableActions(stop-sharing·resume-sharing)에 있을 때만 보여요(06 4-0).
// 다시 공유는 미리보기(새로 보이게 될 내 기록 수)를 먼저 보여 주고 공유 동의를 다시 거쳐요. 미리보기의 recordCount를
// 그대로 보내고, 그사이 기록이 바뀌어 거절되면 새 미리보기를 보여 줘요(CONS-3h)
export interface SharingButtonsProps {
  canStop: boolean
  canResume: boolean
  // 바뀐 문구로 다시 동의(서버 availableActions의 reconsent-sharing). 없으면 버튼을 그리지 않아요
  canReconsent?: boolean
  onReconsent?: () => Promise<boolean>
  // 동의 칸의 "함께 볼 사람"
  counterpartName: string
  // 없으면(목업) 미리보기 없이 기록 수 0으로 보내요
  loadPreview?: () => Promise<ResumeSharingPreview>
  // 저장 결과(성공 true, 실패 false). 실패 안내는 부르는 쪽이 띄워요
  onStop: () => Promise<boolean>
  onResume: (seenRecordCount: number) => Promise<boolean>
  // 이미 열린 Dialog 안에서 쓸 때: 중첩 Dialog 대신 인라인 확인 패널로 그려요
  inlineDialog?: boolean
}

// 호실 홈의 공유 카드
export function SharingCard(props: SharingButtonsProps) {
  if (!props.canStop && !props.canResume && !props.canReconsent) return null
  return (
    <Panel className="mb-5" title="공유">
      {props.canResume && (
        <p className="mb-3">
          공유를 그만둔 상태예요. 지금 남기는 기록은 상대에게 보이지 않아요.
        </p>
      )}
      <SharingButtons {...props} />
    </Panel>
  )
}

// 버튼 두 개와 확인 창. 호실 홈 카드와 설정 공유 내역(06 4-2, #747)이 같이 써요
export function SharingButtons({
  canStop,
  canResume,
  counterpartName,
  loadPreview,
  onStop,
  onResume,
  canReconsent = false,
  onReconsent,
  inlineDialog = false,
}: SharingButtonsProps) {
  const [stopping, setStopping] = useState(false)
  const [resuming, setResuming] = useState(false)
  const [reconsenting, setReconsenting] = useState(false)
  const reconsent = canReconsent && onReconsent ? onReconsent : undefined
  if (!canStop && !canResume && !reconsent) return null

  return (
    <>
      {reconsent && <p className="mb-3">{RECONSENT_INTRO}</p>}
      <div className="actions">
        {reconsent && (
          <Button type="button" onClick={() => setReconsenting(true)}>
            바뀐 문구 보고 동의하기
          </Button>
        )}
        {canResume && (
          <Button type="button" onClick={() => setResuming(true)}>
            다시 공유하기
          </Button>
        )}
        {canStop && (
          <Button
            type="button"
            variant="outline"
            onClick={() => setStopping(true)}
          >
            공유 그만두기
          </Button>
        )}
      </div>
      <ActionDialog
        open={stopping}
        inline={inlineDialog}
        title="이 호실 기록 공유를 그만둘까요?"
        submitLabel="공유 그만두기"
        onClose={() => setStopping(false)}
        onSubmit={async () => {
          if (!(await onStop())) return STOP_FAILED
        }}
      >
        <dl className="consent-list">
          <div>
            <dt>바로 멈추는 것</dt>
            <dd>{STOP_SHARING_TEXT.stops}</dd>
          </div>
          <div>
            <dt>그대로 남는 것</dt>
            <dd>{STOP_SHARING_TEXT.keeps}</dd>
          </div>
          <div>
            <dt>나는 계속</dt>
            <dd>{STOP_SHARING_TEXT.continues}</dd>
          </div>
          <div>
            <dt>다시 함께 쓰려면</dt>
            <dd>{STOP_SHARING_TEXT.again}</dd>
          </div>
        </dl>
      </ActionDialog>
      {reconsent && (
        <ActionDialog
          open={reconsenting}
          inline={inlineDialog}
          title="바뀐 기록 공유 동의"
          submitLabel="동의하고 계속 함께 보기"
          onClose={() => setReconsenting(false)}
          onSubmit={async () => {
            if (!(await reconsent())) return RECONSENT_FAILED
          }}
        >
          <ConsentList
            rows={[
              ["함께 볼 사람", counterpartName],
              ["함께 보는 것", SHARED_ITEMS],
              ["목적", SHARE_PURPOSE],
              ["기간", SHARE_PERIOD],
              ["동의하지 않으면", RECONSENT_DECLINE],
              ["그만둘 수 있어요", SHARE_STOP_ROW],
            ]}
          />
        </ActionDialog>
      )}
      {resuming && (
        <ResumeDialog
          counterpartName={counterpartName}
          loadPreview={loadPreview}
          onResume={onResume}
          onClose={() => setResuming(false)}
          inlineDialog={inlineDialog}
        />
      )}
    </>
  )
}

// 열 때마다 새로 그려 미리보기를 다시 받아요
function ResumeDialog({
  counterpartName,
  loadPreview,
  onResume,
  onClose,
  inlineDialog = false,
}: {
  counterpartName: string
  loadPreview?: () => Promise<ResumeSharingPreview>
  onResume: (seenRecordCount: number) => Promise<boolean>
  onClose: () => void
  inlineDialog?: boolean
}) {
  // 부르는 쪽이 그릴 때마다 새 함수를 넘겨도 창을 연 동안은 처음 받은 함수만 써요(다시 받기는 attempt로만)
  const [load] = useState(() => loadPreview)
  const [preview, setPreview] = useState<Preview>(() =>
    load ? { state: "loading" } : { state: "ready", preview: EMPTY_PREVIEW },
  )
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    if (!load) return
    let alive = true
    load().then(
      (p) => alive && setPreview({ state: "ready", preview: p }),
      (e) => alive && setPreview({ state: "failed", message: errorMessage(e) }),
    )
    return () => {
      alive = false
    }
  }, [load, attempt])

  const ready = preview.state === "ready" ? preview : undefined
  return (
    <ActionDialog
      open
      inline={inlineDialog}
      title="다시 공유하기"
      submitLabel="동의하고 다시 공유하기"
      onClose={onClose}
      onSubmit={async () => {
        if (!ready) return "미리보기를 불러온 뒤에 다시 공유할 수 있어요."
        if (await onResume(ready.preview.recordCount)) return
        if (!load) return RESUME_FAILED
        // 거절 이유를 몰라도 미리보기를 다시 받아요. 기록 수가 바뀌었으면(VERSION_CONFLICT) 새 수와 함께 그 안내만 보여 줘요(#826 B 리뷰)
        try {
          const next = await load()
          setPreview({ state: "ready", preview: next })
          return next.recordCount !== ready.preview.recordCount
            ? RESUME_PREVIEW_CHANGED
            : RESUME_FAILED
        } catch (e) {
          setPreview({ state: "failed", message: errorMessage(e) })
          return RESUME_FAILED
        }
      }}
    >
      {preview.state === "loading" && (
        <p className="muted" role="status">
          <Loader2 className="inline animate-spin" /> 새로 보이게 될 기록을 세고
          있어요
        </p>
      )}
      {preview.state === "failed" && (
        <div className="space-y-2">
          <p role="alert" className="text-sm text-destructive">
            미리보기를 불러오지 못했어요. {preview.message}
          </p>
          <Button
            type="button"
            variant="outline"
            size="sm"
            onClick={() => {
              setPreview({ state: "loading" })
              setAttempt((n) => n + 1)
            }}
          >
            다시 불러오기
          </Button>
        </div>
      )}
      {ready && (
        <>
          <p>{resumePreviewLine(ready.preview)}</p>
          {ready.preview.settled && (
            <p className="muted">{RESUME_SETTLED_TEXT}</p>
          )}
          <ConsentList
            rows={[
              ["함께 볼 사람", counterpartName],
              [
                "함께 보는 것",
                `${SHARED_ITEMS}. 그만둔 동안 남긴 기록도 보여요`,
              ],
              ["목적", SHARE_PURPOSE],
              ["기간", SHARE_PERIOD],
              ["동의하지 않으면", "공유를 그만둔 상태 그대로예요"],
              ["그만둘 수 있어요", SHARE_STOP_ROW],
            ]}
          />
        </>
      )}
    </ActionDialog>
  )
}

const EMPTY_PREVIEW: ResumeSharingPreview = {
  since: "",
  newRepairCases: 0,
  progressNotes: 0,
  photos: 0,
  recordCount: 0,
  settled: false,
}
