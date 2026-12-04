import { describe, expect, test } from "vitest"
import { groupByMark } from "../src/lib/side-by-side-photos"

// 퇴거 비교 묶음은 서버 표시(mark)만 써요. 표시가 없는 부위에 '변화 없음' 같은 이름을 붙이지 않아요
const row = (id: string, mark: string | null) => ({ id, mark })

describe("퇴거 비교 묶음", () => {
  test("거주 중 하자 → 입주 기존 하자 → 그 밖의 기록한 부위 순서이고 묶음 안 순서는 서버 순서다", () => {
    const groups = groupByMark([
      row("a", null),
      row("b", "PREEXISTING"),
      row("c", "DURING_STAY"),
      row("d", "DURING_STAY"),
      row("e", null),
    ])
    expect(groups.map((g) => [g.title, g.rows.map((r) => r.id)])).toEqual([
      ["거주 중 하자", ["c", "d"]],
      ["입주 기존 하자", ["b"]],
      ["그 밖의 기록한 부위", ["a", "e"]],
    ])
  })

  test("빈 묶음은 없고, 표시가 하나도 없으면 제목 없이 한 목록이다", () => {
    expect(groupByMark([row("a", "DURING_STAY")]).map((g) => g.key)).toEqual([
      "DURING_STAY",
    ])
    const plain = groupByMark([row("a", null), row("b", null)])
    expect(plain).toHaveLength(1)
    expect(plain[0].title).toBeUndefined()
    expect(plain[0].rows.map((r) => r.id)).toEqual(["a", "b"])
    expect(groupByMark([])).toEqual([])
  })

  test("모르는 표시는 새로 판단하지 않고 그 밖의 부위에 둔다", () => {
    expect(
      groupByMark([row("a", "SOMETHING_NEW"), row("b", "DURING_STAY")]).map(
        (g) => g.key,
      ),
    ).toEqual(["DURING_STAY", "REST"])
  })
})
