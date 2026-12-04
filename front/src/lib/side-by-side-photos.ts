import type { PartPhoto, SideBySidePart } from "@/data/demo"

export interface SideBySideRow extends SideBySidePart {
  // 그 부위의 입주·퇴거 부위 사진 묶음(남긴 순서)
  moveInPhotos: PartPhoto[]
  moveOutPhotos: PartPhoto[]
}

// 퇴거 나란히 보기(06 4-7 sideBySide)에 부위 사진을 맞춰요(F-11). sideBySide에는 부위 사진이 없어서
// 입주·퇴거 점검 상세의 partPhotos(서버가 준 보이는 범위 그대로)를 부위 ID로 붙이고, 부위 사진만 있는 부위는
// 서버 줄 뒤에 표시 없이 줄을 더해요(03 H "부위 사진 · 퇴거 나란히 보기에 쓰인다"). 부위 ID가 없는 이전 기록은 맞출 곳이 없어 빼요
export function sideBySideRows(
  parts: readonly SideBySidePart[],
  partPhotos: readonly PartPhoto[],
  roomId: string,
): SideBySideRow[] {
  const photos = partPhotos.filter((p) => p.roomId === roomId && p.roomPartId)
  const of = (kind: "in" | "out", partId: string) =>
    photos.filter((p) => p.kind === kind && p.roomPartId === partId)
  const extra: SideBySidePart[] = []
  for (const p of photos) {
    const id = p.roomPartId!
    if (parts.some((x) => x.roomPartId === id)) continue
    if (extra.some((x) => x.roomPartId === id)) continue
    extra.push({
      roomPartId: id,
      partName: p.zone,
      mark: null,
      moveInItemIds: [],
      repairCaseIds: [],
      moveOutItemIds: [],
    })
  }
  return [...parts, ...extra].map((p) => ({
    ...p,
    moveInPhotos: of("in", p.roomPartId),
    moveOutPhotos: of("out", p.roomPartId),
  }))
}

// 퇴거 비교 줄을 서버 표시(mark)로만 묶어요(06 4-7 sideBySide.mark): 거주 중 하자 → 입주 기존 하자 → 그 밖의 기록한 부위.
// 묶음 안 순서는 서버 순서 그대로예요. 표시가 없는 부위에 '변화 없음' 같은 이름을 붙이지 않고, 새로 판단하거나 거르지 않아요.
// 표시가 하나도 없으면 묶지 않아요(제목 없이 지금처럼 한 목록)
export interface SideBySideGroup<T> {
  key: "DURING_STAY" | "PREEXISTING" | "REST"
  title?: string
  rows: T[]
}
export function groupByMark<T extends { mark?: string | null }>(
  rows: readonly T[],
): SideBySideGroup<T>[] {
  const groups: SideBySideGroup<T>[] = [
    {
      key: "DURING_STAY",
      title: "거주 중 하자",
      rows: rows.filter((r) => r.mark === "DURING_STAY"),
    },
    {
      key: "PREEXISTING",
      title: "입주 기존 하자",
      rows: rows.filter((r) => r.mark === "PREEXISTING"),
    },
    {
      key: "REST",
      title: "그 밖의 기록한 부위",
      rows: rows.filter(
        (r) => r.mark !== "DURING_STAY" && r.mark !== "PREEXISTING",
      ),
    },
  ].filter((g) => g.rows.length) as SideBySideGroup<T>[]
  if (groups.length === 1 && groups[0].key === "REST")
    return [{ key: "REST", rows: groups[0].rows }]
  return groups
}
