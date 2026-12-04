import { describe, expect, test, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import type { CauseClaim, Repair } from "../src/data/demo"
import { CauseNotes } from "../src/features/repair/cause-notes"
import { recordTimeText } from "../src/lib/repair-rules"

// 원인 설명 카드의 시각(서버 ISO)을 다른 기록 카드와 같은 한국 시각 글자로 보여요. 저장 값(at)은 바꾸지 않아요
describe("원인 설명 카드 시각", () => {
  test("설명·답·이전 문장의 서버 시각을 원문 그대로 보이지 않는다", () => {
    const at = "2026-12-03T14:54:43.821488Z"
    const answeredAt = "2026-12-03T15:10:00Z"
    const current: CauseClaim = {
      id: "c2",
      by: "세입자",
      basis: "내 추측",
      text: "윗집 배관 같아요",
      at,
      responses: [
        { by: "집주인", agree: false, reason: "아니에요", at: answeredAt },
      ],
      supersedes: "c1",
    } as CauseClaim
    const previous: CauseClaim = {
      ...current,
      id: "c1",
      text: "처음 설명",
      responses: [],
      supersededBy: "c2",
      supersedes: undefined,
    } as CauseClaim
    const repair = {
      id: "r1",
      causes: [current, previous],
    } as unknown as Repair
    const { container } = render(
      <CauseNotes repair={repair} role="세입자" readOnly onCommand={vi.fn()} />,
    )
    expect(container.textContent).not.toMatch(/\d{4}-\d{2}-\d{2}T/)
    expect(
      screen.getAllByText(recordTimeText(at), { exact: false }).length,
    ).toBeGreaterThan(0)
  })
})
