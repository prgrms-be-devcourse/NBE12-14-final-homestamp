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

// onRecord: 상태를 바꾸지 않고 수리 상세로 가요. 상세는 서버 availableActions에 payments가 있을 때만 지불 기록 창을 서버 금액으로 미리 채워 열어요.
// 홈은 누가 기록할 수 있는지 스스로 정하지 않아요(공유 중단·정산 등은 상세의 서버 판단, #772)
export function HomeMoneyNotice({
  line,
  readOnly,
  onRecord,
}: {
  line: HomeMoneyLine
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
            {!readOnly && onRecord && (
              <div className="actions">
                <Button
                  size="sm"
                  variant="outline"
                  onClick={() => onRecord(t.from, t.to, t.amount)}
                >
                  수리 건에서 기록하기
                </Button>
              </div>
            )}
          </>
        )}
      </div>
    </div>
  )
}
