import { post, type RecordRequest } from "@/api/records"
import { endpoints } from "@/api/endpoints"
import { Button } from "@/components/ui/button"
import { Panel, Status } from "@/components/common/blocks"
import {
  uid,
  won,
  type DemoState,
  type Repair,
  type Role,
  type Settlement,
  type SettlementServerState,
} from "@/data/demo"
import { moneyLabel } from "@/lib/activity"
import { moneyGap } from "@/lib/repair-rules"

// 퇴거 정산(시나리오 4의 5·8단계): 열린 수리 건을 먼저 보여 주고, 합의된 부담과 순지출의 차이를 정산 후보로 넣습니다.
// 넣는 것도 제안이라 상대 확인이 필요합니다(기존 정산 항목 동의·이견 흐름을 그대로 씁니다).
export function RepairCandidates({
  repairs,
  settlements,
  role,
  readOnly,
  onOpen,
  onAct,
  serverCandidates,
  settlementId,
  hiddenOpenIds,
}: {
  repairs: Repair[]
  settlements: Settlement[]
  // HTTP: 서버가 센 후보(06 4-8 candidates, SET-2a). 있으면 화면이 다시 계산하지 않아요
  serverCandidates?: SettlementServerState["candidates"]
  // 서버 정산 ID(room.settlement.id)
  settlementId?: string
  // 아래 정산 항목 '확인 대기' 칸에 이미 표시되는 수리 건 ID(중복 표시 방지)
  hiddenOpenIds?: readonly string[]
  role: Role
  readOnly: boolean
  onOpen: (id: string) => void
  // request는 06 4장의 주소(api/records), text·update는 목업이 서버 대신 쓰는 값이에요
  onAct: (
    request: RecordRequest,
    text: string,
    update: (d: DemoState) => void,
  ) => void
}) {
  const hiddenSet = new Set(hiddenOpenIds ?? [])
  const open = repairs.filter(
    (r) =>
      !hiddenSet.has(r.id) &&
      (r.status !== "처리 완료" ||
        !r.proposal ||
        !["합의됨", "비용 없음"].includes(r.proposal.status)),
  )
  type Gap = { amount: number; from: Role; owedTo: Role }
  const allCandidates: { r: Repair; gap: Gap }[] = serverCandidates
    ? serverCandidates.flatMap((c) => {
        const r = repairs.find((x) => x.id === c.repairId)
        return r ? [{ r, gap: c }] : []
      })
    : repairs.flatMap((r) => {
        const gap = moneyGap(r)
        return gap ? [{ r, gap }] : []
      })
  // 이미 아래 정산 항목에 넣은 후보는 중복 표시하지 않아요
  const candidates = allCandidates.filter(
    ({ r }) => !settlements.some((s) => s.repairId === r.id),
  )
  // 서버 정산 ID가 없으면 넣을 곳이 없어요
  const addTo = readOnly ? undefined : settlementId
  if (!open.length && !candidates.length) return null
  return (
    <Panel className="mb-5" title="수리 건 · 정산 후보">
      {open.length > 0 && (
        <>
          <p className="muted mb-3 text-sm">
            수리 또는 수리비 정리가 남은 건이에요.
          </p>
          {open.map((r) => (
            <div className="actions mb-2" key={r.id}>
              <strong>{r.title}</strong>
              {/* 종료 확인 대기는 수리 목록·홈과 같은 말로 보여요(UX-18, repair-stage.ts) */}
              {r.status === "처리 중" && r.closeBy ? (
                <Status tone="progress">다 고쳤는지 확인 중</Status>
              ) : (
                <Status>{r.status}</Status>
              )}
              <Status>돈 · {moneyLabel(r)}</Status>
              <Button size="sm" variant="ghost" onClick={() => onOpen(r.id)}>
                수리 건 보기
              </Button>
            </div>
          ))}
        </>
      )}
      {candidates.length > 0 && (
        <>
          <p className="muted my-3 text-sm">
            수리 건에서 온 후보 · 정산 항목에 넣으면 상대에게 확인을 요청해요.
          </p>
          {candidates.map(({ r, gap }) => (
            <div className="actions mb-2" key={r.id}>
              <strong>{r.title}</strong>
              <span>
                {gap.owedTo === "임차인" ? "+" : "−"}
                {won(gap.amount)} · {gap.from} → {gap.owedTo}
              </span>
              {addTo && (
                <Button
                  size="sm"
                  variant="outline"
                  onClick={() =>
                    onAct(
                      // 후보 넣기(06 4-8 items의 repairCaseId, #513). 금액·방향은 서버가 후보 계산으로 정해요
                      post(endpoints.settlementAction(addTo, "items"), {
                        repairCaseId: r.id,
                      }),
                      `${r.title} · 수리 건 후보 정산 항목 넣기 제안`,
                      (d) => {
                        d.settlements.push({
                          id: uid(),
                          roomId: r.roomId,
                          title: `${r.title} · 수리비 정리`,
                          amount: gap.amount,
                          direction: gap.owedTo === "임차인" ? "가산" : "차감",
                          status: "합의 대기",
                          by: role,
                          reason: `수리 건에서 온 후보 · 합의된 부담과 순지출 차이(${gap.from} → ${gap.owedTo})`,
                          repairId: r.id,
                        })
                      },
                    )
                  }
                >
                  넣기
                </Button>
              )}
            </div>
          ))}
        </>
      )}
    </Panel>
  )
}
