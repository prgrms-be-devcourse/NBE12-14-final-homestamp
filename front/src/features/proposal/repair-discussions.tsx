import { post, proposalIdOf, type RecordRequest } from "@/api/records"
import { proposalBody } from "@/api/repair-money-bodies"
import { endpoints } from "@/api/endpoints"
import { useState } from "react"
import { Button } from "@/components/ui/button"
import { Checkbox } from "@/components/ui/checkbox"
import { Input } from "@/components/ui/input"
import { Textarea } from "@/components/ui/textarea"
import { Choice, Panel, Status } from "@/components/common/blocks"
import { ActionDialog } from "@/components/common/action-dialog"
import { tryOn } from "@/lib/try-on"
import { MoneyInput } from "@/components/common/money-input"
import {
  other,
  won,
  type BurdenLine,
  type Proposal,
  type Repair,
  type Role,
  type Room,
} from "@/data/demo"
import { parseMoney } from "@/lib/money"
import {
  agreeProposal,
  answerChangeProposal,
  confirmedWorkTotal,
  disputeProposal,
  lastAgreement,
  makeProposal,
  pendingWorkPayments,
  pendingWorkTotal,
  proposalText,
  proposalTotalMismatch,
  roomSoloReason,
  withdrawChangeProposal,
  withdrawProposal,
  workTotal,
} from "@/lib/repair-rules"
import { sideName, sideText } from "@/lib/words"
import { Fold } from "@/components/common/fold"
import { History } from "lucide-react"
import { Notice } from "@/components/common/notice"
import { WaitStatus } from "@/components/common/wait-status"
import {
  CurrentProposal,
  PastProposal,
  ProposalDispute,
} from "@/components/common/money-proposal"
import { proposalHead } from "@/lib/words"

// request는 06 4장의 주소(api/records), text·update는 목업이 서버 대신 쓰는 값이에요
type OnAction = (
  request: RecordRequest,
  text: string,
  update: (r: Repair) => void,
) => Promise<boolean> | void
const PLANS = [
  "집주인 전부",
  "세입자 전부",
  "나눠서",
  "제3자 포함",
  "비용 없음",
]

function ProposalCard({ p, title }: { p: Proposal; title: string }) {
  return (
    <PastProposal
      head={proposalHead(
        title,
        p.round,
        sideText(p.by),
        p.at,
        p.withdrawn ? "거둠" : p.closed ? "닫힘" : p.status,
      )}
    >
      <p>
        전체 {won(p.amount)} · {proposalText(p)}
      </p>
      {p.reason && <p className="muted">사유: {p.reason}</p>}
      {p.disputeReason && (
        <p>
          {sideName(p.disputeBy)} 이견: {p.disputeReason}
        </p>
      )}
      {p.closedReason && (
        <small className="muted block">바꾸자는 안 · {p.closedReason}</small>
      )}
    </PastProposal>
  )
}

// 수리비 부담 합의(상태와 규칙 1-2·E). 같은 안에 양측 행동(제안 + 상대 동의)이 있을 때만 합의됨이 됩니다.
export function CostAgreement({
  repair: r,
  room,
  role,
  readOnly,
  onAction,
  bare = false,
}: {
  repair: Repair
  room: Room
  role: Role
  readOnly: boolean
  onAction: OnAction
  // 수리비 카드 안의 한 칸으로 그려요(테스트 피드백 8)
  bare?: boolean
}) {
  const [mode, setMode] = useState<"propose" | "disagree" | null>(null)
  const [withCounter, setWithCounter] = useState(false)
  const [plan, setPlan] = useState("집주인 전부")
  const [error, setError] = useState("")
  const p = r.proposal
  const prevAgreement = lastAgreement(r)
  const stage = r.waits?.proposal
  // HTTP: 서버가 준 수리비 칸(06 4-6 money). 있으면 버튼은 서버 availableActions로만 그리고,
  // 안 ID는 서버가 준 기다리는 안 ID로 보내요(정산 항목 proposalOf·seen과 같은 방식). 목업에는 없어요
  const server = r.moneyServer
  // 수리비 나누기의 기준 금액은 둘 다 확인한 지불의 합(08 6-2·7장). 확인 전 지불이 있으면 이유를 분명히 안내해요.
  const confirmedTotal = server ? server.confirmedTotal : confirmedWorkTotal(r)
  const pendingPayments = pendingWorkPayments(r)
  const pendingTotal = pendingWorkTotal(r)
  // 서버가 이 지불의 행동을 줬으면 답하기(respond)가 있을 때만 내 확인이 필요해요(공유를 그만둬 닫혔으면 없음)
  const needMyPaymentConfirm = pendingPayments.some(
    (x) =>
      x.by !== role &&
      (x.availableActions ? x.availableActions.includes("respond") : true),
  )
  const needTheirPaymentConfirm = pendingPayments.some((x) => x.by === role)
  const counterpart = sideName(other(role))
  const counterpartSubject = counterpart.endsWith("자")
    ? `${counterpart}가`
    : `${counterpart}이`
  const proposalDefaultTotal =
    p?.amount || confirmedTotal || (pendingTotal > 0 ? "" : workTotal(r) || "")
  const can = (a: "agree" | "dispute" | "withdraw") =>
    Boolean(server?.proposalActions.includes(a))
  const proposalOf = (which: "current" | "change" = "current") =>
    server?.proposalId ?? proposalIdOf(r.id, which)
  // [바꾸기]·역제안에 화면이 본 기다리는 안(06 4-6 seenProposalId). 없었으면 보내지 않아요
  const seen = server?.proposalId ? { seenProposalId: server.proposalId } : {}
  // 버튼 판단: 서버 값이 있으면 그 값, 없으면(목업) 화면이 상태로 세요
  const mainWaiting = !r.changeProposal
  const showAgree = server
    ? mainWaiting && can("agree")
    : p?.status === "합의 대기" && p.by !== role && !proposalTotalMismatch(r)
  const showDisagree = server
    ? mainWaiting && can("dispute")
    : p?.status === "합의 대기" && p.by !== role
  const showWithdraw = server
    ? mainWaiting && can("withdraw")
    : p?.status === "합의 대기" && p.by === role && !p.totalChanged
  const waiting = r.changeProposal ?? p
  const proposalsAllowed = server?.actions.includes("proposals")
  const canCounter = server
    ? Boolean(
        proposalsAllowed &&
        server.proposalId &&
        (showDisagree || (r.changeProposal && can("dispute"))),
      )
    : !waiting?.totalChanged && !r.changeProposal
  const showPropose = server
    ? proposalsAllowed && !canCounter
    : (p?.status !== "합의 대기" || p.totalChanged) &&
      !(
        (p?.status === "합의됨" || p?.status === "비용 없음") &&
        r.changeProposal
      )
  const changeAgree = server ? can("agree") : r.changeProposal?.by !== role
  const changeDispute = server ? can("dispute") : r.changeProposal?.by !== role
  const openDisagreement = () => {
    setWithCounter(false)
    setPlan("나눠서")
    setMode("disagree")
  }
  const changeWithdraw = server
    ? can("withdraw")
    : r.changeProposal?.by === role
  const run = async (
    request: RecordRequest,
    text: string,
    update: (x: Repair) => void,
  ) => {
    // 서버 값이면 규칙은 서버가 검사해요(화면 규칙으로 막지 않아요)
    const e = server ? "" : tryOn(r, update)
    if (e) {
      setError(e)
      return e
    }
    setError("")
    if ((await onAction(request, text, update)) === false)
      return "기록을 보내지 못했어요. 다시 시도해 주세요."
  }
  function lines(f: FormData): BurdenLine[] | string {
    if (plan === "비용 없음") return []
    const total = parseMoney(String(f.get("total") || ""))
    if (!Number.isSafeInteger(total) || total <= 0)
      return "전체 금액을 1원 이상으로 입력해 주세요. 돈이 들지 않으면 ‘비용 없음’을 고르세요."
    if (plan === "집주인 전부") return [{ side: "임대인", amount: total }]
    if (plan === "세입자 전부") return [{ side: "임차인", amount: total }]
    const tenant = parseMoney(String(f.get("tenantAmount") || "0"))
    const third =
      plan === "제3자 포함" ? parseMoney(String(f.get("thirdAmount") || "")) : 0
    const label = String(f.get("thirdLabel") || "").trim()
    if (
      plan === "제3자 포함" &&
      (!label || !Number.isSafeInteger(third) || third <= 0)
    )
      return "제3자 설명(예: 윗집)과 제3자 금액을 입력해 주세요. 연락처는 받지 않아요."
    if (!Number.isSafeInteger(tenant) || tenant + third > total)
      return "나눈 금액의 합이 전체 금액을 넘지 않게 입력해 주세요. 나머지는 집주인 부담이에요."
    return [
      ...(plan === "제3자 포함"
        ? [{ side: "제3자" as const, label, amount: third }]
        : []),
      { side: "임차인", amount: tenant },
      { side: "임대인", amount: total - tenant - third },
    ]
  }
  function validatedLines(f: FormData): BurdenLine[] | string {
    if (server && plan !== "비용 없음" && confirmedTotal === 0) {
      return pendingTotal > 0
        ? `아직 확인된 지불 기록이 없어요. 확인 중인 지불 기록(${won(pendingTotal)})의 확인이 끝난 뒤 부담을 제안할 수 있어요.`
        : "아직 확인된 지불 기록이 없어요. 먼저 위에서 지불을 기록하고 상대 확인을 받은 뒤 부담을 제안할 수 있어요. 돈이 들지 않았다면 ‘비용 없음’을 골라 주세요."
    }
    const l = lines(f)
    if (typeof l === "string") return l
    if (server && plan !== "비용 없음") {
      const sum = l.reduce((s, x) => s + x.amount, 0)
      if (sum !== confirmedTotal) {
        return `전체 금액은 둘 다 확인한 지불 합계(${won(confirmedTotal)})와 같아야 해요.`
      }
    }
    return l
  }
  function submitProposal(f: FormData) {
    const l = validatedLines(f)
    if (typeof l === "string") return l
    const reason = String(f.get("reason") || "")
    const preview = {
      lines: l,
      amount: l.reduce((s, x) => s + x.amount, 0),
      payer: "나눠서",
      status: "합의 대기",
      by: role,
    } as Proposal
    return run(
      post(endpoints.proposals(r.id), proposalBody(l, seen)),
      `부담 제안 · ${proposalText(preview)}`,
      (x) => makeProposal(x, role, l, reason),
    )
  }
  const totalGuide =
    confirmedTotal > 0 ? (
      <small className="muted">
        지금 둘 다 확인한 금액은 {won(confirmedTotal)}이에요.
        {pendingTotal > 0
          ? ` 확인 중인 +${won(pendingTotal)}은 확인이 끝나면 포함돼요.`
          : ""}
      </small>
    ) : pendingTotal > 0 ? (
      <p className="rounded-[10px] border border-warn-line bg-warn-soft px-3 py-2 text-xs leading-[1.6] text-warn-ink">
        아직 둘 다 확인한 지불 기록이 없어요. 확인 중인 {won(pendingTotal)}의
        지불 기록 확인이 끝나면 그 금액으로 제안할 수 있어요.
      </p>
    ) : (
      <p className="rounded-[10px] border border-warn-line bg-warn-soft px-3 py-2 text-xs leading-[1.6] text-warn-ink">
        아직 확인된 지불 기록이 없어요. 금액을 나누려면 먼저 위에서 지불을
        기록하고 상대 확인을 받아야 해요. 돈이 들지 않았다면 ‘비용 없음’을 골라
        주세요.
      </p>
    )
  return (
    <Panel title={bare ? "비용 나누기" : "수리비 나누기"} bare={bare}>
      {!bare && (
        <p className="muted">
          하자 사실·원인 설명·수리 진행과 독립적인 비용 합의입니다. 금액만 적고
          비율은 쓰지 않아요.
        </p>
      )}
      <div className="badges">
        {!bare && <Status>{p?.status || "미정"}</Status>}
        <WaitStatus stage={stage} />
      </div>
      {(confirmedTotal > 0 || pendingTotal > 0) &&
        (!bare || (pendingTotal > 0 && confirmedTotal === 0)) && (
          <div className="my-2.5 space-y-1 rounded-[12px] border border-line bg-soft px-3.5 py-2.5 text-[13px] leading-[1.6] text-sub">
            {!bare && (
              <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-0.5">
                <span>
                  확인된 금액{" "}
                  <strong className="font-bold text-ink tabular-nums">
                    {won(confirmedTotal)}
                  </strong>
                </span>
                {pendingTotal > 0 && (
                  <span className="font-semibold text-warn-ink tabular-nums">
                    확인 중 +{won(pendingTotal)}
                  </span>
                )}
              </div>
            )}
            {pendingTotal > 0 && confirmedTotal === 0 && (
              <p className="text-ink">
                {needMyPaymentConfirm && !needTheirPaymentConfirm
                  ? `위 지불 기록에서 먼저 확인해 주시면 ${won(pendingTotal)}에 대해 수리비를 제안할 수 있어요.`
                  : !needMyPaymentConfirm && needTheirPaymentConfirm
                    ? `${counterpartSubject} 위 지불 기록을 확인하면 ${won(pendingTotal)}에 대해 수리비를 제안할 수 있어요.`
                    : `위 지불 기록의 확인이 끝나면 ${won(pendingTotal)}에 대해 수리비를 제안할 수 있어요.`}
              </p>
            )}
            {!bare && pendingTotal > 0 && confirmedTotal > 0 && (
              <p>
                확인 중인 {won(pendingTotal)}은 확인 후 기준 금액에 들어가요.
              </p>
            )}
          </div>
        )}
      {p ? (
        <CurrentProposal
          head={proposalHead(
            "현재 제안",
            p.round,
            `제안한 쪽 ${sideName(p.by)}`,
            p.at,
          )}
          amount={p.amount}
          detail={proposalText(p)}
          reason={p.reason}
        >
          {p.totalChanged && (
            <div className="dispute-callout">
              전체 금액이 바뀌었어요 · 지불 합계 {won(workTotal(r))}.{" "}
              {proposalTotalMismatch(r)
                ? "이 안의 합과 달라 동의할 수 없어요. 새 부담 제안을 내 주세요."
                : "지금 지불 합계와 같아 이 안에 다시 동의할 수 있어요."}
            </div>
          )}
          {!p.totalChanged &&
            p.status === "합의 대기" &&
            proposalTotalMismatch(r) && (
              <div className="dispute-callout">
                부담 금액의 합 {won(proposalTotalMismatch(r)!.sum)}이 전체 금액{" "}
                {won(proposalTotalMismatch(r)!.total)}과 달라요. 합이 맞는
                안이어야 동의할 수 있어요.
              </div>
            )}
          {p.disputeReason && (
            <ProposalDispute
              title={`${sideName(p.disputeBy)}의 비용 이견`}
              reason={p.disputeReason}
            />
          )}
        </CurrentProposal>
      ) : (
        <div className="space-y-1">
          <p className="text-[15px] font-medium text-ink">
            아직 제안이 없어요.
          </p>
          {confirmedTotal === 0 && pendingTotal === 0 && showPropose && (
            <p className="text-sm leading-relaxed text-sub">
              위에서 지불 기록을 먼저 등록하고 확인을 받으면 그 금액으로 부담을
              나눌 수 있어요. 돈이 들지 않았다면 ‘비용 없음’으로 제안할 수
              있어요.
            </p>
          )}
        </div>
      )}
      {r.changeProposal && (
        <div className="dispute-callout">
          <strong>
            바꾸자는 안 있음 · {sideName(r.changeProposal.by)} 제안
            {r.changeProposal.at ? ` · ${r.changeProposal.at}` : ""}
          </strong>
          <p>{proposalText(r.changeProposal)}</p>
          {r.changeProposal.disputeReason && (
            <ProposalDispute
              title="이견 사유"
              reason={r.changeProposal.disputeReason}
            />
          )}
          {r.changeProposal.reason && (
            <p className="muted">{r.changeProposal.reason}</p>
          )}
          <small className="block muted">
            상대가 동의하기 전까지 지금 합의가 유지돼요.
          </small>
          {!readOnly && (changeAgree || changeDispute || changeWithdraw) && (
            <div className="actions mt-2">
              {changeAgree && (
                <Button
                  size="sm"
                  onClick={() =>
                    run(
                      post(
                        endpoints.proposalAction(proposalOf("change"), "agree"),
                      ),
                      `바꾸자는 안 동의 · ${proposalText(r.changeProposal!)}`,
                      (x) => answerChangeProposal(x, role, true),
                    )
                  }
                >
                  동의
                </Button>
              )}
              {changeDispute && (
                <Button size="sm" variant="outline" onClick={openDisagreement}>
                  {canCounter ? "아니에요 · 다른 안" : "아니에요"}
                </Button>
              )}
              {changeWithdraw && (
                <Button
                  size="sm"
                  variant="outline"
                  onClick={() =>
                    run(
                      post(
                        endpoints.proposalAction(
                          proposalOf("change"),
                          "withdraw",
                        ),
                      ),
                      "바꾸자는 안 거둠",
                      (x) => withdrawChangeProposal(x, role),
                    )
                  }
                >
                  제안 거두기
                </Button>
              )}
            </div>
          )}
        </div>
      )}
      {prevAgreement && (
        <Notice>
          이전 합의: {proposalText(prevAgreement)} (
          {prevAgreement.round ? `${prevAgreement.round}회 · ` : ""}
          {sideName(prevAgreement.by)} 제안) · 새 안이 합의될 때까지 함께
          보여요.
        </Notice>
      )}
      {(p?.round || 0) >= 3 && (
        <p className="muted">
          제안 {p!.round}회째예요. 직접 대화로 정한 뒤 제안·동의하면 합의됨으로
          남아요.
        </p>
      )}
      {(roomSoloReason(room) || stage === "미확인") && (
        <p className="muted">
          상대 응답이 없어도 돈 상태는 혼자 합의됨이 되지 않아요.
        </p>
      )}
      {Boolean(r.proposalHistory?.length) && (
        <Fold
          title="이전 제안"
          count={r.proposalHistory!.length}
          icon={<History size={16} />}
          className="mb-3"
        >
          {[...r.proposalHistory!].reverse().map((h, i) => (
            <ProposalCard key={i} p={h} title="제안" />
          ))}
        </Fold>
      )}
      {!readOnly && (
        <div className="actions">
          {p && showAgree && (
            <Button
              onClick={() =>
                run(
                  post(endpoints.proposalAction(proposalOf(), "agree")),
                  `부담 제안 동의 · ${proposalText(p)}`,
                  (x) => agreeProposal(x, role),
                )
              }
            >
              동의
            </Button>
          )}
          {showDisagree && (
            <Button variant="outline" onClick={openDisagreement}>
              {canCounter ? "아니에요 · 다른 안" : "아니에요"}
            </Button>
          )}
          {showWithdraw && (
            <Button
              variant="outline"
              onClick={() =>
                run(
                  post(endpoints.proposalAction(proposalOf(), "withdraw")),
                  "부담 제안 철회",
                  (x) => withdrawProposal(x, role),
                )
              }
            >
              제안 거두기
            </Button>
          )}
          {showPropose && (
            <Button
              variant="outline"
              onClick={() => {
                setPlan("집주인 전부")
                setMode("propose")
              }}
            >
              {!p
                ? "수리비 제안"
                : server &&
                    (showWithdraw || (r.changeProposal && changeWithdraw))
                  ? "바꾸기"
                  : p.status === "합의됨" || p.status === "비용 없음"
                    ? "바꾸자는 새 제안"
                    : "수리비 다시 제안"}
            </Button>
          )}
        </div>
      )}
      {error && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}
      <ActionDialog
        open={mode === "propose"}
        title="비용 부담 제안"
        description="상대가 동의하면 합의돼요."
        submitLabel="제안 보내기"
        onClose={() => setMode(null)}
        onSubmit={submitProposal}
      >
        <div className="field">
          <label>나누는 방식</label>
          <Choice
            label="부담 방식"
            value={plan}
            values={PLANS}
            onChange={setPlan}
          />
        </div>
        {plan !== "비용 없음" && (
          <div className="field">
            <label htmlFor="burden-total">전체 금액 (원)</label>
            <MoneyInput
              id="burden-total"
              name="total"
              defaultValue={proposalDefaultTotal}
              required
            />
            {totalGuide}
          </div>
        )}
        {plan === "제3자 포함" && (
          <div className="form-grid">
            <div className="field">
              <label htmlFor="third-label">제3자 설명</label>
              <Input
                id="third-label"
                name="thirdLabel"
                placeholder="예: 윗집 · 연락처는 적지 않아요"
                required
              />
            </div>
            <div className="field">
              <label htmlFor="third-amount">다른 사람이 낼 금액 (원)</label>
              <MoneyInput id="third-amount" name="thirdAmount" required />
            </div>
          </div>
        )}
        {(plan === "나눠서" || plan === "제3자 포함") && (
          <div className="field">
            <label htmlFor="tenant-amount">
              세입자 부담 (원) · 나머지는 집주인 부담
            </label>
            <MoneyInput
              id="tenant-amount"
              name="tenantAmount"
              defaultValue="0"
              required
            />
          </div>
        )}
        {/* 서버는 수리비 제안 사유를 받지 않아요(06 4-6: reason은 정산 항목에만). 적어도 남지 않으니 서버 값일 때는 칸을 두지 않아요 */}
        {!server && (
          <div className="field">
            <label htmlFor="burden-reason">제안 사유 · 선택</label>
            <Textarea id="burden-reason" name="reason" />
          </div>
        )}
      </ActionDialog>
      <ActionDialog
        open={mode === "disagree"}
        title={canCounter ? "아니에요 · 다른 안" : "아니에요"}
        description={
          waiting
            ? `${sideName(waiting.by)} 제안: ${proposalText(waiting)}`
            : undefined
        }
        submitLabel="보내기"
        onClose={() => setMode(null)}
        onSubmit={(f) => {
          const reason = String(f.get("disagreeReason") || "").trim()
          if (!reason.trim()) return "이유를 입력해 주세요."
          if (!withCounter || !canCounter)
            return run(
              post(endpoints.proposalAction(proposalOf(), "dispute"), {
                reason,
              }),
              `부담 제안 이견 · ${reason}`,
              (x) =>
                r.changeProposal
                  ? answerChangeProposal(x, role, false, reason)
                  : disputeProposal(x, role, reason),
            )
          const l = validatedLines(f)
          if (typeof l === "string") return l
          const preview = {
            lines: l,
            amount: l.reduce((s, x) => s + x.amount, 0),
            payer: "나눠서",
            status: "합의 대기",
            by: role,
          } as Proposal
          return run(
            post(
              endpoints.proposals(r.id),
              proposalBody(l, { ...seen, disputeReason: reason }),
            ),
            `부담 이견 + 다른 안 · ${reason} · ${proposalText(preview)}`,
            (x) => makeProposal(x, role, l, "", { disputeReason: reason }),
          )
        }}
      >
        <div className="field">
          <label htmlFor="disagree-reason">이유 (필수)</label>
          <Textarea
            id="disagree-reason"
            name="disagreeReason"
            required
            placeholder="예: 출장비 영수증이 빠져 있어요."
          />
        </div>
        {canCounter && (
          <label className="consent">
            <Checkbox
              checked={withCounter}
              onCheckedChange={(v) => setWithCounter(Boolean(v))}
            />
            다른 안 제안하기 (선택)
          </label>
        )}
        {canCounter && withCounter && (
          <div className="svc-summary space-y-3">
            <div className="field">
              <label>나누는 방식</label>
              <Choice
                label="부담 방식"
                value={plan}
                values={PLANS}
                onChange={setPlan}
              />
            </div>
            {plan !== "비용 없음" && (
              <div className="field">
                <label htmlFor="d-total">전체 금액 (원)</label>
                <MoneyInput
                  id="d-total"
                  name="total"
                  defaultValue={proposalDefaultTotal}
                  required
                />
                {totalGuide}
              </div>
            )}
            {plan === "제3자 포함" && (
              <div className="form-grid">
                <div className="field">
                  <label htmlFor="d-third-label">제3자 설명</label>
                  <Input
                    id="d-third-label"
                    name="thirdLabel"
                    placeholder="예: 윗집 · 연락처는 적지 않아요"
                    required
                  />
                </div>
                <div className="field">
                  <label htmlFor="d-third-amount">
                    다른 사람이 낼 금액 (원)
                  </label>
                  <MoneyInput id="d-third-amount" name="thirdAmount" required />
                </div>
              </div>
            )}
            {(plan === "나눠서" || plan === "제3자 포함") && (
              <div className="field">
                <label htmlFor="d-tenant-amount">
                  세입자 부담 (원) · 나머지는 집주인 부담
                </label>
                <MoneyInput
                  id="d-tenant-amount"
                  name="tenantAmount"
                  defaultValue="0"
                  required
                />
              </div>
            )}
          </div>
        )}
        {canCounter && withCounter && (
          <p className="muted">상대가 새 안에 동의하면 합의돼요.</p>
        )}
      </ActionDialog>
    </Panel>
  )
}
