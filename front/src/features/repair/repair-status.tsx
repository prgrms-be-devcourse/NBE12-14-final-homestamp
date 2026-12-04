import { useState, type ComponentType, type ReactNode } from "react"
import { Camera, RotateCcw, Wrench } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Textarea } from "@/components/ui/textarea"
import { Choice, Status } from "@/components/common/blocks"
import { ActionDialog } from "@/components/common/action-dialog"
import type { Repair, Role, Room } from "@/data/demo"
import { hasAction, type RepairAction } from "@/api/actions"
import {
  RespondButtons,
  type RespondAnswer,
} from "@/components/common/respond-buttons"
import {
  ReaskWait,
  SupplementRequest,
} from "@/components/common/supplement-request"
// 화면은 표시용 값만 계산해요. 상태를 바꾸는 판단은 수리 건 API(목업·서버)가 해요.
import {
  afterPhotoHint,
  reaskWaitDays,
  hasAfterPhoto,
  roomSoloReason,
  soloReasonText,
} from "@/lib/repair-rules"
import { versionOf } from "@/lib/versions"
import { recordDate } from "@/api/http-repair-view"
import { ackText, sideName, waitLabel } from "@/lib/words"
import type { RepairCommand } from "@/features/repair/use-repair-case"

const CLOSE_WITH_ACK = "네, 하자도 맞아요"
const CLOSE_WITHOUT_ACK = "하자는 따로 답할게요"

// 수리 상태·하자 인정 표시(상태와 규칙 D). 비회원 링크 화면에서도 같은 표시를 씁니다.
// compact: 상세 화면 제목 옆에 수리 상태·하자 인정·수리 시작 표시가 이미 있어 겹치는 배지를 뺍니다.
export function RepairBadges({
  r,
  room,
  repairs,
  onOpenRepair,
  compact,
}: {
  r: Repair
  room: Room
  repairs: Repair[]
  onOpenRepair?: (id: string) => void
  compact?: boolean
}) {
  const solo = roomSoloReason(room)
  const prev = r.recurrenceOf
    ? repairs.find((x) => x.id === r.recurrenceOf)
    : undefined
  const later = repairs.filter((x) => x.recurrenceOf === r.id)
  const badges = [
    !compact && r.status === "처리 완료" && (
      <Status key="done">
        {r.soloClosed
          ? `처리 완료(${sideName(r.soloClosed)} 확인)`
          : "처리 완료(둘 다 확인)"}
      </Status>
    ),
    !compact && !(solo === "상대 없음" && r.ack === "확인 대기") && (
      <Status key="ack">{`하자 · ${ackText(r.ack)}`}</Status>
    ),
    r.waits?.ack === "재통지" && (
      <Status key="reack">하자 확인 재통지됨</Status>
    ),
    !compact && r.startFlag && <Status key="start">{r.startFlag}</Status>,
    !compact && r.closeBy && (
      <Status key="close">
        종료 확인 대기 · {r.closeBy} 요청
        {r.waits?.close ? ` · ${waitLabel(r.waits.close)}` : ""}
      </Status>
    ),
    /* 상대 없음은 호실 맨 위 "혼자 기록하고 있어요" 안내 하나로 알려요(테스트 피드백 6) */
    r.soloReason && r.soloReason !== "상대 없음" && (
      <Status key="solo">{r.soloReason}</Status>
    ),
    r.confirmRequested && (
      <Status key="confirm-req">{`종료 확인 요청됨 · 상대 연결 뒤${r.waits?.soloclose ? ` · ${waitLabel(r.waits.soloclose)}` : ""}`}</Status>
    ),
    /* 상대가 아직 없으면 줄마다 붙이지 않고 호실 맨 위에 한 번만 보여요(08-화면-기본-틀 8장). */
    !r.soloReason &&
      solo &&
      solo !== "상대 없음" &&
      r.status !== "처리 완료" && (
        <Status key="room-solo">{soloReasonText[solo]}</Status>
      ),
  ].filter(Boolean)
  if (
    !badges.length &&
    !r.ackDispute &&
    !r.closeObjection &&
    !prev &&
    !later.length
  )
    return null
  return (
    <div className={compact ? "space-y-3" : "mb-5 space-y-3"}>
      {badges.length > 0 && <div className="badges">{badges}</div>}
      {r.ackDispute && (
        <div className="dispute-callout">
          <strong>
            {sideName(r.ackDispute.by)} ·{" "}
            {r.ackDispute.type === "보류"
              ? "보충 요청됨 · 더 필요한 게 있어요"
              : "이견 · 사실과 달라요"}
          </strong>
          <small className="block">{r.ackDispute.at}</small>
          <p>{r.ackDispute.reason}</p>
        </div>
      )}
      {r.closeObjection && (
        <div className="dispute-callout">
          <strong>
            {sideName(r.closeObjection.by)} · 이견 · 아직 안 됐어요
          </strong>
          <small className="block">{recordDate(r.closeObjection.at)}</small>
          <p>{r.closeObjection.reason}</p>
        </div>
      )}
      {prev && (
        <p className="muted">
          이전 수리 건 이후 재발 ·{" "}
          {onOpenRepair ? (
            <Button
              variant="link"
              className="h-auto p-0"
              onClick={() => onOpenRepair(prev.id)}
            >
              {prev.title} ({prev.date})
            </Button>
          ) : (
            `${prev.title} (${prev.date})`
          )}
        </p>
      )}
      {later.length > 0 && (
        <p className="muted">
          이 건 이후 재발 ·{" "}
          {later.map((x) =>
            onOpenRepair ? (
              <Button
                key={x.id}
                variant="link"
                className="h-auto p-0 mr-2"
                onClick={() => onOpenRepair(x.id)}
              >
                {x.title} ({x.date})
              </Button>
            ) : (
              <span key={x.id}>{x.title} </span>
            ),
          )}
        </p>
      )}
    </div>
  )
}

interface Act {
  key: string
  label: string
  icon?: ComponentType<{ size?: number; "aria-hidden"?: boolean }>
  outline?: boolean
  responds?: boolean
  onClick: () => void
}
interface ActionsProps {
  r: Repair
  room: Room
  role: Role
  // 서버가 준 지금 누를 수 있는 행동(GET /api/repair-cases/{id}의 availableActions)
  actions: readonly RepairAction[]
  // 수리 건 API로 행동을 보내요(06 4장 /api/repair-cases/{id}/…). 오류면 문구를 돌려줘요.
  onCommand: (call: RepairCommand) => Promise<string | undefined>
  onRecur: (r: Repair) => void
  // 수리를 시작한 뒤 다음 할 일(진행 상황 남기기)을 이어서 물어요
  onStarted?: () => void
  // 하자 응답 버튼 바로 위에 보여 줄 근거(수리 전 사진 썸네일·설명). 모바일에서 사진이 버튼보다 한참 아래라 답하기 전에 보게 해요(UX-12)
  respondEvidence?: ReactNode
}
export function RepairActions({
  r,
  room,
  role,
  actions,
  onCommand,
  onRecur,
  onStarted,
  respondEvidence,
}: ActionsProps) {
  const [mode, setMode] = useState<"notyet" | "reopen" | "close-ack" | null>(
    null,
  )
  // 하자 인정은 미리 고르지 않아요. 직접 고른 것만 보내요(F-6, 06 REP-3a)
  const [closeAck, setCloseAck] = useState("")
  const [error, setError] = useState("")
  // 판단은 서버가 해요. 화면은 보내고, 돌아온 오류 문구만 보여 줘요.
  const exec = async (call: RepairCommand) => {
    const e = await onCommand(call)
    setError(e ?? "")
    return e
  }
  const solo = roomSoloReason(room)
  const ackPending = ["확인 대기", "상대 미확인"].includes(r.ack)
  // 상대 없음(초대 전)은 호실 맨 위 "혼자 기록하고 있어요" 안내로 이미 알려서, 여기서는 같이 하다 혼자가 된 이유만 보여요
  const reasons = [
    solo === "상대 없음" ? undefined : solo,
    r.waits?.ack === "미확인" ? "상대 미확인" : undefined,
    r.waits?.close === "미확인" ? "상대 미확인" : undefined,
  ].filter(Boolean)
  const has = (a: RepairAction) => hasAction(actions, a)
  // 버튼은 서버가 준 availableActions에 있는 것만 그려요(08 0장 원칙 6).
  // 상태 행동은 헤더 메뉴로 빼지 않고 모두 '지금 할 일' 한 자리에 고정해, 단계가 바뀌면 같은 자리에서 이름만 바뀌게 해요.
  // 하자 응답은 공통 부품(RespondButtons)으로 따로 그려요. 여기에는 그 밖의 행동만 모아요.
  // 본 모습 번호를 함께 보내요(REP-7d·7j). 그사이 바뀌었으면 서버가 VERSION_CONFLICT로 거절해요.
  const respond = (answer: RespondAnswer, reason: string) =>
    exec((api, s) =>
      api.respond(s, r.id, { answer, reason, seenVersionNo: versionOf(r) }),
    )
  const acts: Act[] = []
  if (has("start"))
    acts.push({
      key: "start",
      label: "수리 시작",
      icon: Wrench,
      // 수리 시작이 주 버튼인 것은 하자가 확인됐을 때예요(06 화면표 S-12 "하자 맞아요 · 수리 시작 전").
      // 내가 답할 하자가 있거나, 보충 요청·이견을 받았거나(주 버튼은 [보충하고 다시 확인 요청]), 상대 확인을 기다리는 중이면 보조로 내려요
      outline:
        has("respond") ||
        has("supplement") ||
        (solo !== "상대 없음" &&
          (r.ack === "확인 대기" || r.ack === "보충 요청" || r.ack === "이견")),
      onClick: () =>
        exec((api, s) => api.start(s, r.id)).then((e) => {
          if (!e) onStarted?.()
        }),
    })
  if (has("close-alone") && !r.closeBy && solo)
    acts.push({
      key: "solo-close",
      // 상대가 없으면 호실 맨 위 "혼자 기록하고 있어요" 안내로 이미 알려서 "혼자"를 붙이지 않아요
      label: solo === "상대 없음" ? "수리 완료" : "혼자 수리 완료",
      onClick: () => exec((api, s) => api.closeAlone(s, r.id)),
    })
  if (has("request-close"))
    acts.push({
      key: "request-close",
      label: "수리 완료 요청",
      outline: acts.some((a) => !a.outline),
      onClick: () => exec((api, s) => api.requestClose(s, r.id)),
    })
  if (has("confirm-close") && r.closeBy)
    acts.push({
      key: "confirm-close",
      label: "수리 완료 확인",
      responds: true,
      onClick: () => {
        if (r.author !== role && ackPending) {
          setCloseAck("")
          setMode("close-ack")
        } else exec((api, s) => api.confirmClose(s, r.id))
      },
    })
  if (has("not-yet"))
    acts.push({
      key: "notyet",
      label: "아직 안 됐어요",
      outline: true,
      responds: true,
      onClick: () => setMode("notyet"),
    })
  if (has("close-alone") && r.closeBy === role)
    acts.push({
      key: "unconfirmed-close",
      label: "혼자 수리 완료",
      onClick: () => exec((api, s) => api.closeAlone(s, r.id)),
    })
  // 혼자 종료된 건을 늦게 확인(08 8장)
  if (has("confirm-close") && r.soloClosed)
    acts.push({
      key: "confirm-solo",
      label: "수리 완료 확인",
      responds: true,
      onClick: () => exec((api, s) => api.confirmClose(s, r.id)),
    })
  if (has("reopen"))
    acts.push({
      key: "reopen",
      label: "다시 열기",
      icon: RotateCcw,
      outline: true,
      responds: true,
      onClick: () => setMode("reopen"),
    })
  if (has("recur"))
    acts.push({
      key: "recur",
      // 06 화면표 S-12 버튼 이름과 같게. 재발 창 제목도 같은 이름이에요
      label: "같은 곳 재발 · 새 수리 건",
      outline: true,
      onClick: () => onRecur(r),
    })
  const canRespond = has("respond")
  const canSupplement = has("supplement")
  const showReask =
    r.author === role &&
    (r.ack === "보충 요청" || r.ack === "이견") &&
    reaskWaitDays(r.reaskedAt) > 0
  const needsAfterPhoto =
    has("photos") && r.status === "처리 중" && !r.closeBy && !hasAfterPhoto(r)
  if (
    !acts.length &&
    !canRespond &&
    !canSupplement &&
    !showReask &&
    !needsAfterPhoto &&
    !error &&
    !mode
  )
    return null
  const responseActions = acts.filter((act) => act.responds)
  const availableActions = acts.filter((act) => !act.responds)
  const renderActions = (items: Act[]) => (
    <div className="actions mt-1.5">
      {items.map((act) => (
        <Button
          key={act.key}
          size="sm"
          variant={act.outline ? "outline" : "default"}
          onClick={act.onClick}
        >
          {act.icon && <act.icon />}
          {act.label}
        </Button>
      ))}
    </div>
  )
  return (
    <div className="repair-actions space-y-3">
      {reasons.length > 0 && (
        <div className="info-box">
          <div>
            <strong>
              혼자 진행할 수 있어요 · {[...new Set(reasons)].join(", ")}
            </strong>
            {[...new Set(reasons)].map((x) => (
              <p key={x}>{soloReasonText[x as keyof typeof soloReasonText]}</p>
            ))}
          </div>
        </div>
      )}
      {canRespond && respondEvidence}
      {canRespond && (
        <RespondButtons
          onRespond={respond}
          answered={
            r.ack === "보충 요청"
              ? "NEED_MORE"
              : r.ack === "이견"
                ? "DISPUTE"
                : undefined
          }
          note="하자가 있다는 확인이에요. 수리비는 따로 정해요."
        />
      )}
      {canSupplement ? (
        <SupplementRequest
          waitDays={reaskWaitDays(r.reaskedAt)}
          onSupplement={(data) =>
            exec((api, s) => api.supplement(s, r.id, data))
          }
        />
      ) : (
        // 내가 등록한 하자가 보류·이견을 받았는데 7일이 안 지나 서버가 보충을 주지 않으면 언제부터 되는지 보여요
        showReask && <ReaskWait reaskedAt={r.reaskedAt} />
      )}
      {responseActions.length > 0 && renderActions(responseActions)}
      {availableActions.length > 0 && (
        <div
          className={
            canRespond || responseActions.length > 0
              ? "border-t border-line/70 pt-2.5"
              : undefined
          }
        >
          <h2 className="m-0 text-xs font-bold text-sub">할 수 있는 일</h2>
          {renderActions(availableActions)}
        </div>
      )}
      {has("recur") && (
        // 끝난 건은 다시 열지 않아요(06 REP-5d). 이 건의 기록은 그대로 두고 새 수리 건이 이 건을 가리켜요
        <p className="muted m-0 text-sm">
          이 건은 다시 열지 않아요. 같은 곳이 또 고장 나면 새 수리 건으로 남기고
          이 건과 이어요.
        </p>
      )}
      {needsAfterPhoto && (
        <p className="muted flex items-center gap-1.5 text-sm">
          <Camera size={14} className="shrink-0" aria-hidden />
          {/* 수리 후 사진은 권장이에요. 서버는 종료 요청·확인·혼자 종료에 사진을 요구하지 않아요(03 D·06 REP-5, OBS-1) */}
          <span>{afterPhotoHint(solo === "상대 없음")}</span>
        </p>
      )}
      {error && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}

      <ActionDialog
        open={mode === "notyet"}
        title="아직 안 됐어요"
        onClose={() => setMode(null)}
        onSubmit={(f) =>
          exec((api, s) =>
            api.notYet(s, r.id, { reason: String(f.get("reason") || "") }),
          )
        }
      >
        <div className="field">
          <label htmlFor="notyet-reason">사유 · 필수</label>
          <Textarea id="notyet-reason" name="reason" required />
        </div>
      </ActionDialog>
      <ActionDialog
        open={mode === "reopen"}
        title="다시 열기"
        description="상대가 혼자 종료한 건을 사유와 함께 다시 엽니다. 처리 중으로 돌아가고 종료 확인을 다시 받아야 해요."
        onClose={() => setMode(null)}
        onSubmit={(f) =>
          exec((api, s) =>
            api.reopen(s, r.id, { reason: String(f.get("reason") || "") }),
          )
        }
      >
        <div className="field">
          <label htmlFor="reopen-reason">사유 · 필수</label>
          <Textarea id="reopen-reason" name="reason" required />
        </div>
      </ActionDialog>
      <ActionDialog
        open={mode === "close-ack"}
        title="수리 완료 확인"
        description="하자 확인이 아직 남아 있어요. 수리 완료를 확인하면서 하자에도 답할 수 있어요."
        submitLabel="수리 완료 확인"
        submitDisabled={!closeAck}
        onClose={() => setMode(null)}
        onSubmit={() =>
          // 하자 "맞아요"만 종료 확인과 함께 보내요(06 REP-3a). 보류·이견은 하자 응답으로 따로
          !closeAck
            ? "하자도 확인할지 골라 주세요"
            : exec((api, s) =>
                api.confirmClose(
                  s,
                  r.id,
                  closeAck === CLOSE_WITH_ACK
                    ? { alsoAckDefect: true, seenVersionNo: versionOf(r) }
                    : { alsoAckDefect: false },
                ),
              )
        }
      >
        <div className="field">
          <label>이 하자가 있었다는 것도 확인할까요?</label>
          <Choice
            label="하자 인정"
            placeholder="골라 주세요"
            value={closeAck}
            values={[CLOSE_WITH_ACK, CLOSE_WITHOUT_ACK]}
            onChange={setCloseAck}
          />
        </div>
        {closeAck === CLOSE_WITHOUT_ACK && (
          <p className="muted">
            수리 끝만 확인해요. 하자가 사실과 다르면 하자 줄의 [아니에요 · 더
            필요해요]로 남겨요.
          </p>
        )}
      </ActionDialog>
    </div>
  )
}
