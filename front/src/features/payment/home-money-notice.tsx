import { Wallet } from "lucide-react"
import { Button } from "@/components/ui/button"
import { won, type Role } from "@/data/demo"
import type { HomeMoneyLine } from "@/api/answers"
import { sideName } from "@/lib/words"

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
  if (!t) return null
  return (
    <div className="info-box">
      <Wallet size={20} aria-hidden />
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
        <p>
          돌려줄 돈 · {sideName(t.from)} → {sideName(t.to)} {won(t.amount)}
        </p>
        {!readOnly && onRecord && (
          <Button
            size="sm"
            variant="outline"
            onClick={() => onRecord(t.from, t.to, t.amount)}
          >
            지불 기록
          </Button>
        )}
      </div>
    </div>
  )
}
