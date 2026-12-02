import { useState } from "react"
import { Button } from "@/components/ui/button"
import { Textarea } from "@/components/ui/textarea"
import { RadioGroup, RadioGroupItem } from "@/components/ui/radio-group"
import { ActionDialog } from "@/components/common/action-dialog"

// 응답 두 버튼(08-화면-기본-틀 2장, 09 5장 "같은 뜻은 한 부품").
// 하자, 지불 금액, 점검 항목, 송금, 고친 내용, 상황 변화 모두 이 부품 하나로 답해요.
// API는 기록마다 respond 하나: ACK(맞아요) / NEED_MORE(보류) / DISPUTE(이견). 보류·이견은 사유가 필수예요.
export type RespondAnswer = "ACK" | "NEED_MORE" | "DISPUTE"
const answerWord: Record<Exclude<RespondAnswer, "ACK">, string> = {
  NEED_MORE: "더 필요한 게 있어요",
  DISPUTE: "사실과 달라요",
}

export function RespondButtons({
  onRespond,
  answered,
  note,
  size = "default",
  ackLabel = "맞아요",
}: {
  // 오류 문구를 돌려주면 창이나 버튼 옆에 보여요
  onRespond: (
    answer: RespondAnswer,
    reason: string,
  ) => string | void | Promise<string | void>
  // 이미 보류·이견으로 답했으면 (맞아요로 답 바꾸기)만 보여요. [맞아요]는 되돌리는 버튼이 없어요.
  answered?: "NEED_MORE" | "DISPUTE"
  // 버튼 아래 한 줄(예: 하자의 "수리비는 따로 정해요")
  note?: string
  size?: "default" | "sm"
  // [맞아요] 자리의 말. 보낸 쪽 송금 기록에 받은 쪽이 답할 때는 [받았어요](08 10장)
  ackLabel?: string
}) {
  const [open, setOpen] = useState(false)
  const [ackOpen, setAckOpen] = useState(false)
  const [answer, setAnswer] = useState<"NEED_MORE" | "DISPUTE" | "">("")
  const [error, setError] = useState("")
  const [confirming, setConfirming] = useState(false)
  // 보류·이견을 [맞아요]로 바꾸면 되돌릴 수 없어서(03 "나중에 답 바꾸기", 06 REP-2f) 누르기 전에 한 번 더 물어요
  if (answered)
    return (
      <div className="space-y-1">
        <Button
          type="button"
          variant="link"
          size="sm"
          className="px-0"
          onClick={() => {
            setError("")
            setConfirming(true)
          }}
        >
          (맞아요로 답 바꾸기)
        </Button>
        {error && !confirming && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        <ActionDialog
          open={confirming}
          title={`${ackLabel}로 답을 바꿀까요?`}
          description={`바꾸면 ${answered === "NEED_MORE" ? "보류" : "이견"}에서 ${ackLabel}로 남고, ${ackLabel}는 다시 바꿀 수 없어요. 이전 답은 기록에 그대로 남아요.`}
          submitLabel={`${ackLabel}로 바꾸기`}
          onClose={() => setConfirming(false)}
          onSubmit={() =>
            Promise.resolve(onRespond("ACK", "")).then((r) => r || undefined)
          }
        >
          {null}
        </ActionDialog>
      </div>
    )
  return (
    <div className="space-y-1.5">
      <div className="actions">
        <Button
          type="button"
          size={size}
          onClick={() => {
            setError("")
            setAckOpen(true)
          }}
        >
          {ackLabel}
        </Button>
        <Button
          type="button"
          size={size}
          variant="outline"
          onClick={() => {
            setAnswer("")
            setError("")
            setOpen(true)
          }}
        >
          아니에요 · 더 필요해요
        </Button>
      </div>
      {note && <p className="muted text-sm">{note}</p>}
      {error && !open && !ackOpen && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}
      <ActionDialog
        open={ackOpen}
        title={`${ackLabel}로 확인할까요?`}
        description={`${note ? `${note} ` : ""}확인한 뒤에는 되돌릴 수 없어요.`}
        submitLabel={`${ackLabel} 확인`}
        onClose={() => setAckOpen(false)}
        onSubmit={() =>
          Promise.resolve(onRespond("ACK", "")).then((r) => r || undefined)
        }
      >
        {null}
      </ActionDialog>
      <ActionDialog
        open={open}
        title="어떤 건가요?"
        description="원래 기록은 그대로 두고, 고른 답과 사유가 옆에 나란히 남아요."
        submitLabel="보내기"
        onClose={() => setOpen(false)}
        onSubmit={(f) => {
          if (!answer) return "더 필요한 게 있는지, 사실과 다른지 골라 주세요."
          const reason = String(f.get("reason") || "").trim()
          if (!reason) return "사유를 입력해 주세요."
          return Promise.resolve(onRespond(answer, reason)).then(
            (r) => r || undefined,
          )
        }}
      >
        <RadioGroup
          aria-label="답 고르기"
          value={answer}
          onValueChange={(v) => setAnswer(v as "NEED_MORE" | "DISPUTE")}
        >
          {(["NEED_MORE", "DISPUTE"] as const).map((a) => (
            <label key={a} className="flex cursor-pointer items-start gap-2.5">
              <RadioGroupItem value={a} className="mt-1" />
              <span>
                <strong className="font-semibold">{answerWord[a]}</strong>
                {a === "NEED_MORE" && (
                  <small className="muted block">사진, 근거, 원인 확인</small>
                )}
              </span>
            </label>
          ))}
        </RadioGroup>
        <div className="field">
          <label htmlFor="respond-reason">사유 · 필수</label>
          <Textarea id="respond-reason" name="reason" required />
        </div>
      </ActionDialog>
    </div>
  )
}
