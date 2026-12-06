import { useState } from "react"
import { Input } from "@/components/ui/input"
import { Textarea } from "@/components/ui/textarea"
import { Choice } from "@/components/common/blocks"
import { Notice } from "@/components/common/notice"
import { MoneyInput } from "@/components/common/money-input"
import { FormDialog } from "@/components/common/form-dialog"
import { post, settlementIdOf, withKey } from "@/api/records"
import { useSubmitKey } from "@/lib/use-submit-key"
import { endpoints } from "@/api/endpoints"
import { itemDirectionOf } from "@/api/http-settlement-view"
import { uid, type Role } from "@/data/demo"
import { parseMoney } from "@/lib/money"
import type { Commit } from "@/lib/record-commands"

// 정산 항목 제안(SET-2). 상대가 동의하기 전에는 계산한 금액에 넣지 않아요.
// 서버의 정산 항목 넣기(06 4-8 `{direction, category, amount, reason}`)에는 부위 칸이 없어 부위를 받지 않아요

// settlementId: 서버 정산 ID(room.settlement.id). 아직 받지 못했으면 자리표(settlementIdOf)를 써요
export function SettlementItemForm({
  roomId,
  settlementId,
  role,
  commit,
  onCancel,
}: {
  roomId: string
  settlementId?: string
  role: Role
  commit: Commit
  onCancel: () => void
}) {
  const [direction, setDirection] = useState("차감")
  const [error, setError] = useState("")
  const { key } = useSubmitKey()
  return (
    <FormDialog
      title="정산 항목 추가"
      error={error}
      onError={setError}
      onCancel={onCancel}
      submitLabel="제안 보내기"
      onSubmit={(text) => {
        const amount = parseMoney(text("amount"))
        if (!Number.isSafeInteger(amount) || amount < 0) {
          setError("금액은 0 이상의 정수로 입력해 주세요.")
          return
        }
        return commit(
          withKey(
            post(
              endpoints.settlementAction(
                settlementId ?? settlementIdOf(roomId),
                "items",
              ),
              {
                direction: itemDirectionOf(direction as "가산" | "차감"),
                category: text("title"),
                amount,
                reason: text("description"),
              },
            ),
            key,
          ),
          `${text("title")} · 정산 항목 제안`,
          (d) =>
            d.settlements.push({
              id: uid(),
              roomId,
              title: text("title"),
              amount,
              direction: direction as "가산" | "차감",
              status: "합의 대기",
              by: role,
              reason: text("description"),
            }),
        )
      }}
    >
      <div className="field">
        <label htmlFor="title">정산 항목</label>
        <Input
          id="title"
          name="title"
          placeholder="예: 퇴거 월 관리비"
          maxLength={30}
          required
        />
      </div>
      <div className="form-grid">
        <div className="field">
          <label htmlFor="amount">금액 (원)</label>
          <MoneyInput id="amount" name="amount" required />
        </div>
        <div className="field">
          <label>계산 방향</label>
          <Choice
            value={direction}
            values={["차감", "가산"]}
            onChange={setDirection}
            label="계산 방향"
          />
        </div>
      </div>
      <div className="field">
        <label htmlFor="description">제안 사유</label>
        <Textarea id="description" name="description" required />
      </div>
      <Notice>상대가 동의하기 전에는 계산한 금액에 반영하지 않아요.</Notice>
    </FormDialog>
  )
}
