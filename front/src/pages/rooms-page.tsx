import { useState } from "react"
import {
  ArrowRight,
  Building2,
  ChevronRight,
  House,
  Search,
  X,
} from "lucide-react"
import { Button } from "@/components/ui/button"
import { Card, CardContent } from "@/components/ui/card"
import { Input } from "@/components/ui/input"
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs"
import { CountChip } from "@/components/common/fold"
import { StatusTag } from "@/components/common/home-dashboard"
import { EmptyState } from "@/components/common/states"
import { won, type DemoState, type Room } from "@/data/demo"
import { connectionText, sideOf } from "@/lib/workflows"

type RoomFilter = "전체" | "사는 집" | "관리하는 호실" | "수리 중"

// 내 호실 목록(GET /api/rooms). 2열 컴팩트 카드 + 호실이 여러 개일 때 필터·검색으로 한눈에 찾아요(06 S-03).
export function RoomsPage({
  db,
  roomId,
  accountId,
  accessibleRooms,
  nextStep,
  onOpenRoom,
}: {
  db: DemoState
  roomId: string
  accountId?: string
  accessibleRooms: Room[]
  nextStep: (r: Room) => string
  onOpenRoom: (id: string) => void
}) {
  const [filter, setFilter] = useState<RoomFilter>("전체")
  const [search, setSearch] = useState("")

  const openRepairsOf = (id: string) =>
    db.repairs.filter((x) => x.roomId === id && x.status !== "처리 완료").length

  const liveAll = accessibleRooms.filter(
    (r) => sideOf(r, accountId) === "임차인",
  )
  const ownAll = accessibleRooms.filter(
    (r) => sideOf(r, accountId) === "임대인",
  )
  const repairingCount = accessibleRooms.filter(
    (r) => openRepairsOf(r.id) > 0,
  ).length

  const filterChips: { value: RoomFilter; count: number }[] = [
    { value: "전체", count: accessibleRooms.length },
    ...(liveAll.length > 0
      ? [{ value: "사는 집" as const, count: liveAll.length }]
      : []),
    ...(ownAll.length > 0
      ? [{ value: "관리하는 호실" as const, count: ownAll.length }]
      : []),
    { value: "수리 중", count: repairingCount },
  ]
  const activeFilter: RoomFilter = filterChips.some((c) => c.value === filter)
    ? filter
    : "전체"

  const q = search.trim()
  const filtered = accessibleRooms.filter((r) => {
    const matchesSearch = !q || r.name.includes(q) || r.address.includes(q)
    if (!matchesSearch) return false
    if (activeFilter === "사는 집") return sideOf(r, accountId) === "임차인"
    if (activeFilter === "관리하는 호실")
      return sideOf(r, accountId) === "임대인"
    if (activeFilter === "수리 중") return openRepairsOf(r.id) > 0
    return true
  })

  const roomCard = (r: Room) => {
    const openRepairs = openRepairsOf(r.id)
    const isCurrent = r.id === roomId
    const isLandlord = sideOf(r, accountId) === "임대인"
    return (
      <Card
        className={`svc-card svc-room-card py-4! gap-0! ${isCurrent ? "is-current" : ""}`}
        key={r.id}
      >
        <CardContent className="flex h-full flex-col gap-3 px-4!">
          <div className="flex items-start gap-2.5">
            <span className="svc-room-icon size-9! rounded-[10px]!" aria-hidden>
              {isLandlord ? <Building2 size={18} /> : <House size={18} />}
            </span>
            <div className="min-w-0 flex-1">
              <div className="flex items-center gap-1.5">
                <h2 className="truncate text-[16px] leading-snug font-bold text-ink">
                  {r.name}
                </h2>
                {isCurrent && (
                  <span className="shrink-0 rounded-full bg-brand-soft px-2 py-0.5 text-xs font-bold text-brand">
                    보는 중
                  </span>
                )}
              </div>
              <p className="truncate text-xs text-sub">
                {r.address || "주소 미입력"}
              </p>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-1.5">
            <StatusTag>{r.status}</StatusTag>
            <StatusTag>{connectionText(r)}</StatusTag>
            {openRepairs > 0 && (
              <StatusTag raw tone="progress">
                {`수리 진행 ${openRepairs}건`}
              </StatusTag>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-x-3 gap-y-1 rounded-xl bg-soft px-3 py-2 text-xs text-sub">
            <span>
              입주{" "}
              <strong className="font-semibold text-ink">
                {r.since || "미입력"}
              </strong>
            </span>
            <span className="text-line-strong" aria-hidden>
              ·
            </span>
            <span>
              보증금{" "}
              <strong className="font-semibold text-ink tabular-nums">
                {r.deposit === undefined ? "미입력" : won(r.deposit)}
              </strong>
            </span>
          </div>

          <div className="mt-auto flex flex-wrap items-center justify-between gap-2 pt-0.5">
            {(() => {
              const step = nextStep(r)
              const redundantRepairCount =
                openRepairs > 0 && step.startsWith("진행 중인 수리")
              return !redundantRepairCount ? (
                <p className="svc-next m-0! min-w-0 flex-1 truncate text-[13px]!">
                  <ArrowRight size={13} className="shrink-0" aria-hidden />
                  <span className="truncate">{step}</span>
                </p>
              ) : null
            })()}
            <Button
              size="sm"
              className="ml-auto shrink-0 max-sm:w-full"
              variant={isCurrent ? "default" : "outline"}
              onClick={() => onOpenRoom(r.id)}
            >
              호실 상태 보기
              <ChevronRight size={15} aria-hidden />
            </Button>
          </div>
        </CardContent>
      </Card>
    )
  }

  const live = filtered.filter((r) => sideOf(r, accountId) === "임차인")
  const own = filtered.filter((r) => sideOf(r, accountId) === "임대인")
  const splitGroups =
    activeFilter === "전체" && !q && live.length > 0 && own.length > 0
  const gridClass = "grid grid-cols-1 gap-4 md:grid-cols-2"

  return (
    <div className="space-y-6">
      {accessibleRooms.length > 1 && (
        <div className="flex min-w-0 flex-wrap items-center justify-between gap-4 max-md:gap-3">
          <Tabs
            value={activeFilter}
            onValueChange={(v) => setFilter(v as RoomFilter)}
            className="w-full min-w-0 md:w-auto max-md:-mx-[18px] max-md:w-[calc(100%+36px)] max-md:overflow-x-auto max-md:px-[18px] max-md:py-0.5 max-md:[scrollbar-width:none] max-md:[&::-webkit-scrollbar]:hidden"
          >
            <TabsList className="flex h-auto w-auto flex-wrap items-center justify-start gap-2 rounded-none bg-transparent p-0 max-md:w-max max-md:flex-nowrap">
              {filterChips.map(({ value, count }) => (
                <TabsTrigger
                  key={value}
                  value={value}
                  data-chip
                  className="min-h-10 flex-none gap-1.5 rounded-full border border-line bg-white py-0 pr-3 pl-3.5 text-sm leading-none font-semibold whitespace-nowrap text-sub shadow-none hover:border-line-strong hover:text-ink data-active:border-brand data-active:bg-brand data-active:text-white group-data-[variant=default]/tabs-list:data-active:shadow-none"
                >
                  {value}
                  <span
                    className={`inline-flex h-5 min-w-[22px] items-center justify-center rounded-full px-1.5 text-xs leading-none font-bold tabular-nums in-data-active:bg-white/20 in-data-active:text-white ${count ? "bg-chip text-sub" : "bg-soft text-sub"}`}
                    aria-hidden
                  >
                    {count}
                  </span>
                </TabsTrigger>
              ))}
            </TabsList>
          </Tabs>
          <div className="relative w-full md:w-56">
            <Search
              size={16}
              className="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-sub"
              aria-hidden
            />
            <Input
              className="h-11 w-full bg-white pr-9 pl-9 text-base"
              aria-label="내 호실 검색"
              placeholder="호실 이름 · 주소 검색"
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
      )}

      {!filtered.length ? (
        <div className="rounded-2xl border border-line bg-white p-6">
          <EmptyState
            title={
              q ? `‘${q}’에 맞는 호실이 없어요` : "이 조건에 맞는 호실이 없어요"
            }
            description="다른 필터를 고르거나 검색어를 바꿔 보세요."
          />
        </div>
      ) : splitGroups ? (
        <div className="space-y-8">
          <section>
            <h2 className="room-group-title">
              사는 집 <CountChip>{live.length}</CountChip>
            </h2>
            <div className={gridClass}>{live.map(roomCard)}</div>
          </section>
          <section>
            <h2 className="room-group-title">
              관리하는 호실 <CountChip>{own.length}</CountChip>
            </h2>
            <div className={gridClass}>{own.map(roomCard)}</div>
          </section>
        </div>
      ) : (
        <div className={gridClass}>{filtered.map(roomCard)}</div>
      )}
    </div>
  )
}
