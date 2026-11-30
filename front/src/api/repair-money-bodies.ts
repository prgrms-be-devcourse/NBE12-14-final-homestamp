import type { BurdenLine, Payment, Role } from "@/data/demo"

// 수리 건 돈 요청의 본문(06 4-6 payments·proposals). 화면 값(임차인·임대인·업체·제3자)을 서버 값으로 바꿔요.

type Payer = NonNullable<Payment["payer"]>
type Payee = NonNullable<Payment["payee"]>
const SIDE = { 임차인: "TENANT", 임대인: "LANDLORD" } as const

// 부담 안 줄 → `{kind, thirdPartyLabel, amount}`. 0원 줄은 보내지 않아요(합은 같아요).
// 줄이 없으면 비용 없음(noCost, 줄 합계 0원은 서버가 거절해요)
export function proposalBody(
  lines: readonly BurdenLine[],
  extra: { seenProposalId?: string; disputeReason?: string } = {},
) {
  const paying = lines.filter((l) => l.amount > 0)
  return {
    lines: paying.map((l) => ({
      kind: l.side === "제3자" ? "THIRD_PARTY" : SIDE[l.side],
      thirdPartyLabel: l.side === "제3자" ? (l.label ?? null) : null,
      amount: l.amount,
    })),
    noCost: paying.length === 0,
    ...(extra.seenProposalId ? { seenProposalId: extra.seenProposalId } : {}),
    ...(extra.disputeReason !== undefined
      ? { disputeReason: extra.disputeReason }
      : {}),
  }
}

// 지불의 낸 사람·받는 사람 → `{kind, label}`. 받는 사람이 낸 사람의 상대 당사자면 COUNTERPART예요.
// 서버로 나타낼 수 없는 조합(제3자가 당사자에게, 당사자가 자기에게)은 오류 글자를 돌려줘요.
// 관계 설명(label)은 제3자일 때만 보내요(업체 이름은 받지 않아요, 06 MONEY-1b)
export function paymentParties(
  payer: Payer,
  payee: Payee,
  payerLabel?: string,
  payeeLabel?: string,
):
  | {
      payer: { kind: string; label: string | null }
      payee: { kind: string; label: string | null }
    }
  | string {
  // 제3자의 관계 설명은 서버가 1~30자로 받아요(비우면 거절)
  if (
    (payer === "제3자" && !payerLabel?.trim()) ||
    (payee === "제3자" && !payeeLabel?.trim())
  )
    return "제3자가 누구인지 관계를 적어 주세요(예: 윗집)."
  const payerBody =
    payer === "제3자"
      ? { kind: "THIRD_PARTY", label: payerLabel ?? null }
      : { kind: SIDE[payer], label: null }
  let payeeBody: { kind: string; label: string | null }
  if (payee === "업체") payeeBody = { kind: "VENDOR", label: null }
  else if (payee === "제3자")
    payeeBody = { kind: "THIRD_PARTY", label: payeeLabel ?? null }
  else if (payer === "제3자")
    return "제3자가 낸 돈은 받는 사람을 업체나 제3자로 골라 주세요."
  else if (payee === (payer as Role)) return "낸 사람과 받는 사람이 같아요."
  else payeeBody = { kind: "COUNTERPART", label: null }
  return { payer: payerBody, payee: payeeBody }
}
