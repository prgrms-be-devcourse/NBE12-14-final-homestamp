import { useState } from "react"
import { post, type RecordRequest } from "@/api/records"
import { endpoints } from "@/api/endpoints"
import type { CorrectionAction } from "@/api/actions"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Textarea } from "@/components/ui/textarea"
import { ActionDialog } from "@/components/common/action-dialog"
import { MoneyInput } from "@/components/common/money-input"
import {
  CorrectionHistory,
  CorrectionPanel,
} from "@/components/common/correction-box"
import {
  paymentEditRequest,
  resubmitRequest,
  respondRequest,
} from "@/features/repair/correction-requests"
import { pendingValue } from "@/lib/corrections"
import { parseMoney } from "@/lib/money"
import { AMOUNT_FIELD, PAID_ON_FIELD } from "@/lib/repair-rules"
import { todayKey } from "@/lib/workflows"
import {
  won,
  type DemoState,
  type FactCorrection,
  type Role,
  type Transfer,
} from "@/data/demo"

type Fix = FactCorrection<string | number>
const fixValue = (v: string | number) =>
  /^\d+$/.test(String(v)) ? won(Number(v)) : String(v)

// 정산 송금의 [고치기]와 고친 내용(06 4-6 POST /api/corrections, SET-4c·4d, 03 G).
// [고치기]는 서버가 송금에 corrections를 줄 때만 그려요(기록한 측). 수리 지불의 [고치기]와 같은 칸(금액·날짜)과 같은 상자예요.
// 결과는 서버가 정해요: 상대가 수령 확인하기 전이면 바로 바뀌고(SET-4c), 확인한 뒤면 상대가 확인해야 바뀌어요(SET-4d).
// 고친 내용의 응답·다시 내기·거두기 버튼은 고친 내용마다 서버가 준 행동으로만 그려요
export function TransferCorrections({
  t,
  role,
  readOnly,
  canCorrect,
  correctionActionsOf,
  onAction,
}: {
  t: Transfer
  role: Role
  readOnly?: boolean
  // 이 송금에 서버가 corrections를 줬는지
  canCorrect: boolean
  correctionActionsOf: (
    c: Fix,
    list: readonly Fix[],
  ) => readonly CorrectionAction[]
  onAction: (
    request: RecordRequest,
    text: string,
    update: (draft: DemoState) => void,
  ) => void
}) {
  const [open, setOpen] = useState(false)
  const fixes: Fix[] = t.server?.corrections ?? []
  const versionNo = t.server?.versionNo ?? 1
  // 상대가 수령 확인(맞아요)한 판이 있거나 고친 내용 행이 있으면 도장이 있어요. 그때는 사유가 필수예요(06 고치기 줄)
  const stamped = t.server?.confirmedAmount != null || fixes.length > 0
  const nowAmount = String(pendingValue(fixes, AMOUNT_FIELD) ?? t.amount)
  const nowPaidOn = String(pendingValue(fixes, PAID_ON_FIELD) ?? t.at)
  const label = `${t.direction} ${won(t.amount)}`
  const send = (request: RecordRequest, text: string) =>
    onAction(request, `${label} · ${text}`, () => {})
  return (
    <>
      <CorrectionPanel
        list={fixes}
        stageOf={() => undefined}
        role={role}
        readOnly={readOnly}
        format={fixValue}
        actionsOf={(c) => correctionActionsOf(c, fixes)}
        onRespond={(c, answer, reason) =>
          send(
            respondRequest(
              c.id,
              answer,
              versionNo,
              answer === "ACK" ? undefined : reason,
            ),
            answer === "ACK"
              ? `송금 고친 내용 확인(${c.field})`
              : `송금 고친 내용 ${answer === "NEED_MORE" ? "보충 요청" : "이견"}(${c.field}) · ${reason}`,
          )
        }
        // 송금에는 사진이 붙지 않아요(서버가 업로드 표를 VALIDATION_FAILED로 거절). 설명만 더해 다시 요청해요
        onResubmit={(c, data) =>
          data.photos.length
            ? "송금 기록에는 사진을 붙이지 않아요. 사진을 빼고 설명만 남겨 주세요."
            : send(
                resubmitRequest(c.id, data),
                `송금 고친 내용 다시 요청(${c.field})`,
              )
        }
        onWithdraw={(c) =>
          send(
            post(endpoints.correctionAction(c.id, "withdraw")),
            `송금 고친 내용 거둠(${c.field})`,
          )
        }
      />
      <CorrectionHistory
        list={fixes}
        stageOf={() => undefined}
        format={fixValue}
      />
      {canCorrect && !readOnly && (
        <div className="actions">
          <Button size="sm" variant="outline" onClick={() => setOpen(true)}>
            고치기
          </Button>
        </div>
      )}
      <ActionDialog
        open={open}
        title="송금 고치기"
        description={
          stamped
            ? "고친 내용은 상대가 확인해야 바뀌어요. 그전까지는 지금 기록이 그대로 쓰여요."
            : "상대가 받았다고 확인하기 전이면 바로 고쳐지고, 확인한 뒤면 상대가 확인해야 바뀌어요. 고친 이력은 남아요."
        }
        submitLabel={stamped ? "확인 요청" : "고치기"}
        onClose={() => setOpen(false)}
        onSubmit={(f) => {
          const amount = parseMoney(String(f.get("amount") || ""))
          // 송금은 1원 이상(06 고치기 줄 "송금의 칸은 amount(1 이상 정수)")
          if (!Number.isSafeInteger(amount) || amount < 1)
            return "고친 금액을 1원 이상으로 입력해 주세요."
          const paidOn = String(f.get("paidOn") || "")
          if (!paidOn) return "날짜를 골라 주세요."
          if (paidOn > todayKey()) return "날짜는 오늘이나 그 전이어야 해요."
          if (String(amount) === nowAmount && paidOn === nowPaidOn)
            return "바뀐 내용이 없어요."
          const reason = String(f.get("reason") || "")
          const changed = [
            String(amount) !== nowAmount &&
              `${won(Number(nowAmount))} → ${won(amount)}`,
            paidOn !== nowPaidOn && `${nowPaidOn} → ${paidOn}`,
          ]
            .filter(Boolean)
            .join(" · ")
          send(
            paymentEditRequest(
              { id: t.id, amount: t.amount, paidOn: t.at },
              fixes,
              { amount, paidOn },
              reason,
              "SETTLEMENT_TRANSFER",
            ),
            `${stamped ? "송금 고친 내용 남김" : "송금 고쳤어요"} · ${changed}`,
          )
        }}
      >
        <div className="form-grid">
          <div className="field">
            <label htmlFor={`fix-transfer-amount-${t.id}`}>금액 (원)</label>
            <MoneyInput
              key={`a:${t.id}:${nowAmount}`}
              id={`fix-transfer-amount-${t.id}`}
              name="amount"
              defaultValue={nowAmount}
              required
            />
          </div>
          <div className="field">
            <label htmlFor={`fix-transfer-paid-on-${t.id}`}>
              {t.server?.byReceiver ? "받은 날짜" : "보낸 날짜"}
            </label>
            <Input
              key={`d:${t.id}:${nowPaidOn}`}
              id={`fix-transfer-paid-on-${t.id}`}
              name="paidOn"
              type="date"
              defaultValue={nowPaidOn}
              max={todayKey()}
              required
            />
          </div>
        </div>
        <div className="field">
          <label htmlFor={`fix-transfer-reason-${t.id}`}>
            왜 바꾸나요{stamped ? " · 필수" : " · 상대가 확인한 뒤면 필수"}
          </label>
          <Textarea
            id={`fix-transfer-reason-${t.id}`}
            name="reason"
            maxLength={2000}
            required={stamped}
          />
        </div>
      </ActionDialog>
    </>
  )
}
