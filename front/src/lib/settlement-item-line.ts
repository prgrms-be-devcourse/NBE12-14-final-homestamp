import type { Settlement } from "@/data/demo"
import { sideText } from "@/lib/words"

// 정산 항목 카드의 둘째 줄("현재 제안 2회 · 집주인 쪽 · 사유"). 서버가 주지 않은 회차·제안한 측은
// "1회"나 보는 사람 쪽으로 지어내지 않고 빼요(F-18, F-7과 같은 방식). API는 바꾸지 않아요
export const settlementItemLine = (
  s: Pick<Settlement, "round" | "by" | "proposerUnknown" | "reason">,
) =>
  [
    s.round ? `현재 제안 ${s.round}회` : "현재 제안",
    s.proposerUnknown ? undefined : sideText(s.by),
    s.reason || undefined,
  ]
    .filter(Boolean)
    .join(" · ")
