import { Info, Search, X } from "lucide-react"
import { Input } from "@/components/ui/input"
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs"
import { CountChip } from "@/components/common/fold"
import { EmptyState } from "@/components/common/states"
import { RepairGridCard } from "@/components/common/home-dashboard"
import type { Event, Repair, Role } from "@/data/demo"
import { daysSince, lastActivity } from "@/lib/activity"
import {
  nextForMe,
  REPAIR_GROUP_TITLE,
  repairGroup,
  type ServerMoneyView,
  type RepairGroup,
} from "@/lib/repair-stage"
import { monthDay } from "@/lib/words"

// 하자·수리 통합 목록: 수리 진행과 수리비 부담을 한 화면에 합치고, 카드 안에서 수리 상태 / 수리비 상태 태그를 나눠 보여 줘요.
// 마지막 기록 시각을 짧게: 오늘 / 어제 / N일 전
const agoText = (days?: number) =>
  days === undefined
    ? undefined
    : days <= 0
      ? "오늘"
      : days === 1
        ? "어제"
        : `${days}일 전`

const FILTERS = ["전체", "내 차례", "진행 중", "수리 완료", "수리비 남음"]

export function RepairsPage({
  alone = false,
  role,
  repairs,
  moneyLeft,
  money,
  filter,
  setFilter,
  search,
  setSearch,
  tabCount,
  detail,
  events,
  asOf,
}: {
  role: Role
  // 지금 호실에 아직 상대가 없나(확인 기다림을 숨겨요)
  alone?: boolean
  repairs: Repair[]
  // 목업의 "N일째"는 경과 기록으로 세요(서버 모드는 수리 건의 lastActionAt)
  events: Event[]
  // 공유를 그만둬 보이는 범위를 고정한 시각(ISO). 없으면 null·undefined
  asOf?: string | null
  moneyLeft: Repair[]
  // 처리 완료 건의 단계 글을 고를 서버 판단(#778). 없으면 화면 계산
  money?: ServerMoneyView
  openCount?: number
  filter: string
  setFilter: (v: string) => void
  search: string
  setSearch: (v: string) => void
  tabCount: (v: string) => number
  detail: (id: string) => void
}) {
  return (
    <>
      {/* 상태 탭 + 검색. 휴대폰: 탭은 화면 폭 안에서만 옆으로 밀어 보고(오른쪽 끝 흐림), 검색은 아래 전체 폭 */}
      <div className="mb-6 flex min-w-0 flex-wrap items-center justify-between gap-4 max-lg:flex-col max-lg:items-stretch max-md:gap-3">
        <Tabs
          value={filter}
          onValueChange={(v) => setFilter(String(v))}
          className="w-full min-w-0 lg:w-auto max-md:-mx-[18px] max-md:w-[calc(100%+36px)] max-md:overflow-x-auto max-md:px-[18px] max-md:py-0.5 max-md:[mask-image:linear-gradient(to_right,#000_calc(100%-24px),transparent)] max-md:[scrollbar-width:none] max-md:[&::-webkit-scrollbar]:hidden"
        >
          <TabsList className="flex h-auto w-auto flex-wrap items-center justify-start gap-2 rounded-none bg-transparent p-0 max-md:w-max max-md:flex-nowrap">
            {FILTERS.map((v) => {
              const count = tabCount(v)
              const warnChip = v === "수리비 남음" && count > 0
              return (
                <TabsTrigger
                  key={v}
                  value={v}
                  data-chip
                  className="min-h-10 flex-none gap-1.5 rounded-full border border-line bg-white py-0 pr-3 pl-3.5 text-sm leading-none font-semibold whitespace-nowrap text-sub shadow-none hover:border-line-strong hover:text-ink data-active:border-brand data-active:bg-brand data-active:text-white group-data-[variant=default]/tabs-list:data-active:shadow-none"
                >
                  {v}
                  <span
                    className={`inline-flex h-5 min-w-[22px] items-center justify-center rounded-full px-1.5 text-xs leading-none font-bold tabular-nums in-data-active:bg-white/20 in-data-active:text-white ${warnChip ? "bg-wait-soft text-wait-ink" : count ? "bg-chip text-sub" : "bg-soft text-sub"}`}
                  >
                    {count}
                    <span className="sr-only">건</span>
                  </span>
                </TabsTrigger>
              )
            })}
          </TabsList>
        </Tabs>
        <div className="relative max-lg:w-full">
          <Search
            size={16}
            className="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-sub"
            aria-hidden
          />
          <Input
            className="h-11 w-56 bg-white pr-9 pl-9 text-base max-lg:w-full"
            aria-label="하자 기록 검색"
            placeholder="제목 · 부위로 검색"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
          {search && (
            <button
              type="button"
              aria-label="검색어 지우기"
              onClick={() => setSearch("")}
              className="absolute top-1/2 right-1.5 grid size-8 -translate-y-1/2 place-items-center rounded-md text-sub hover:bg-hover hover:text-ink focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-brand"
            >
              <X size={15} aria-hidden />
            </button>
          )}
        </div>
      </div>
      {/* 바깥 흰 패널 없이 페이지 바탕 위에 바로 네모 카드를 배치해 이중 테두리를 없애요 */}
      <div className="space-y-4">
        {asOf && (
          // 공유를 그만둔 뒤에는 그 시각까지의 기록으로 보여요(03 6-6 9번, 06 4-6 asOf)
          <p className="flex items-start gap-2 rounded-xl border border-line bg-white px-4 py-3 text-[13px] leading-[1.6] text-sub">
            <Info size={16} className="mt-0.5 shrink-0" aria-hidden />
            {`${monthDay(asOf)} 기준 기록이에요. 공유를 그만둔 뒤 상대가 남긴 것은 보이지 않아요.`}
          </p>
        )}
        {(() => {
          const q = search.trim()
          const items = repairs.filter(
            (r) =>
              (!q || r.title.includes(q) || r.zone.includes(q)) &&
              (filter === "전체" ||
                (filter === "내 차례"
                  ? Boolean(nextForMe(r, role))
                  : filter === "수리비 남음"
                    ? moneyLeft.some((m) => m.id === r.id)
                    : filter === "진행 중"
                      ? r.status !== "처리 완료"
                      : r.status === "처리 완료")),
          )
          const cardItem = (r: Repair) => (
            <RepairGridCard
              key={r.id}
              r={r}
              role={role}
              alone={alone}
              serverMoney={money}
              onOpen={() => detail(r.id)}
              // 마지막 당사자 행동이 언제였나(03 G "멈춘 기간", 06 4-6 lastActionAt). 시작 전·처리 중에서만.
              // "N일째"는 무엇의 N일째인지 알기 어려워 "오늘 / N일 전"으로 써요(테스트 피드백 17)
              ago={
                r.status !== "처리 완료" && !r.closeBy
                  ? agoText(daysSince(lastActivity(r, events)))
                  : undefined
              }
            />
          )
          // 전체 보기는 "내가 할 일 → 상대 답 기다리는 중 → 진행 중 → 끝난 수리"로 묶어요(빈 묶음은 숨김)
          const grouped = filter === "전체" && !q
          const order: RepairGroup[] = ["mine", "theirs", "progress", "done"]
          const gridClass =
            "grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3"
          return items.length ? (
            grouped ? (
              <div className="flex flex-col gap-8">
                {order.map((g) => {
                  const list = items.filter(
                    (r) => repairGroup(r, role, money) === g,
                  )
                  return list.length ? (
                    <section key={g} className="flex flex-col gap-3">
                      <h3 className="flex items-center gap-2 px-0.5 text-sm font-bold text-ink">
                        <span>{REPAIR_GROUP_TITLE[g]}</span>{" "}
                        <CountChip>{list.length}</CountChip>
                      </h3>
                      <div className={gridClass}>{list.map(cardItem)}</div>
                    </section>
                  ) : null
                })}
              </div>
            ) : (
              <div className={gridClass}>{items.map(cardItem)}</div>
            )
          ) : (
            <div className="rounded-2xl border border-line bg-white p-6">
              <EmptyState
                title={
                  q
                    ? `‘${q}’에 맞는 기록이 없어요`
                    : repairs.length
                      ? "이 조건에 해당하는 기록이 없어요"
                      : "아직 남긴 하자 기록이 없어요"
                }
                description={
                  repairs.length
                    ? "다른 탭을 고르거나 검색어를 바꿔 보세요."
                    : "고장이나 하자를 사진과 함께 남겨 두면 상대와 같은 기록을 볼 수 있어요."
                }
              />
            </div>
          )
        })()}
      </div>
    </>
  )
}
