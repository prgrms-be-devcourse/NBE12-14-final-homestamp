import { Wallet } from "lucide-react"
import { Button } from "@/components/ui/button"
import { won, type Role } from "@/data/demo"
import type { HomeMoneyLine } from "@/api/answers"
import { sideName, withSubject } from "@/lib/words"

// 홈 "수리비 정리가 남은 수리" 한 건의 이유(06 4-2 moneyLeft, MONEY-5a·5b). 서버가 준 이유와 금액만 보여요.
// 금액은 AMOUNT_GAP일 때만 있어요. 미정·합의 대기·이견에는 금액을 붙이지 않아요(합의 전 금액은 효과가 없음, #369).
const REASON_TEXT: Record<HomeMoneyLine["reason"], string> = {
  UNDECIDED: "수리비를 누가 낼지 아직 정하지 않았어요.",
  WAITING_AGREEMENT: "수리비 제안이 상대 답을 기다리고 있어요.",
  DISPUTED: "수리비에 이견이 있어요.",
  AMOUNT_GAP: "정한 몫과 실제로 낸 돈이 달라요.",
}

// onRecord: 수리 상세에서 지불 기록 창을 미리 채워 열어요. 서버가 준 금액 그대로예요
export function HomeMoneyNotice({
  line,
  role,
  readOnly,
  onRecord,
}: {
  line: HomeMoneyLine
  role: Role
  readOnly: boolean
  onRecord?: (from: Role, to: Role, amount: number) => void
}) {
  const t = line.transfer
  return (
    <div className="info-box">
      <Wallet size={20} />
      <div className="space-y-1">
        <p>
          <strong>수리비 정리가 남았어요</strong>
        </p>
        <p>{REASON_TEXT[line.reason]}</p>
        {t && (
          <>
            <p>
              <strong>
                {withSubject(sideName(t.to))} {sideName(t.from)} 몫까지 냈어요.{" "}
                {won(t.amount)}을 돌려줬다면 기록해 주세요.
              </strong>
            </p>
            {!readOnly && onRecord && (role === t.from || role === t.to) && (
              <div className="actions">
                <Button
                  size="sm"
                  variant="outline"
                  onClick={() => onRecord(t.from, t.to, t.amount)}
                >
                  {role === t.from ? "보냈어요" : "받았어요"}
                </Button>
              </div>
            )}
          </>
        )}
      </div>
    </div>
  )
}
