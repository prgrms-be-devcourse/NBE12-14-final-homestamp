import { expect, test } from "vitest"
import {
  clearAllDrafts,
  DRAFT_TTL_MS,
  loadDraft,
  saveDraft,
} from "../src/lib/answer-draft"
import type { AnswerChoice } from "../src/api/answers"

// 확인 카드에서 고르고 보내지 않은 것(03 1-4 "보내기 전에는 답이 아니다", 06 NOTI-7d)
function memoryStorage() {
  const map = new Map<string, string>()
  return {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => void map.set(k, v),
    removeItem: (k: string) => void map.delete(k),
    get length() {
      return map.size
    },
    key: (i: number) => [...map.keys()][i] ?? null,
    map,
  }
}
const choices: AnswerChoice[] = [
  { requestId: "a", answer: "ACK", idempotencyKey: "ka" },
  {
    requestId: "b",
    answer: "NEED_MORE",
    reason: "영수증",
    idempotencyKey: "kb",
  },
  { requestId: "c", answer: "DISPUTE", reason: "달라요", idempotencyKey: "kc" },
]
const NOW = Date.parse("2026-11-29T00:00:00Z")
const open = new Set(["a", "b", "c"])

test("보내지 않고 닫아도 같은 기기에서 다시 열면 고른 것이 그대로다", () => {
  // NOTI-7d: 세 건을 고르고 탭을 닫았다 → "아직 보내지 않은 고른 것 3건"
  const s = memoryStorage()
  saveDraft("member-1", choices, NOW, s)
  expect(loadDraft("member-1", open, NOW + 60_000, s)).toEqual(choices)
})

test("24시간이 지나면 남긴 것을 지운다", () => {
  const s = memoryStorage()
  saveDraft("member-1", choices, NOW, s)
  expect(loadDraft("member-1", open, NOW + DRAFT_TTL_MS, s)).toEqual([])
  expect(s.map.size).toBe(0)
})

test("그사이 다른 곳에서 답했거나 닫힌 건은 뺀다", () => {
  const s = memoryStorage()
  saveDraft("member-1", choices, NOW, s)
  expect(
    loadDraft("member-1", new Set(["a", "c"]), NOW, s).map((c) => c.requestId),
  ).toEqual(["a", "c"])
})

test("계정마다 따로 남긴다", () => {
  const s = memoryStorage()
  saveDraft("member-1", choices, NOW, s)
  expect(loadDraft("member-2", open, NOW, s)).toEqual([])
})

test("고른 것이 없으면 남긴 것을 지운다", () => {
  const s = memoryStorage()
  saveDraft("member-1", choices, NOW, s)
  saveDraft("member-1", [], NOW, s)
  expect(s.map.size).toBe(0)
})

test("로그아웃하면 이 기기의 모든 계정 것을 지우고 다른 값은 그대로 둔다", () => {
  const s = memoryStorage()
  saveDraft("member-1", choices, NOW, s)
  saveDraft("member-2", choices, NOW, s)
  s.setItem("other", "keep")
  clearAllDrafts(s)
  expect([...s.map.keys()]).toEqual(["other"])
})

test("모양이 깨진 값은 읽지 않는다", () => {
  const s = memoryStorage()
  s.setItem("homestamp.answer-draft.member-1", "{not json")
  expect(loadDraft("member-1", open, NOW, s)).toEqual([])
  s.setItem(
    "homestamp.answer-draft.member-1",
    JSON.stringify({
      savedAt: NOW,
      choices: [{ requestId: "a", answer: "YES" }],
    }),
  )
  expect(loadDraft("member-1", open, NOW, s)).toEqual([])
})

test("저장소를 쓸 수 없으면 남기지 않고 넘어간다", () => {
  const broken = {
    getItem: () => {
      throw new Error("blocked")
    },
    setItem: () => {
      throw new Error("blocked")
    },
    removeItem: () => {
      throw new Error("blocked")
    },
    length: 0,
    key: () => null,
  }
  expect(() => saveDraft("member-1", choices, NOW, broken)).not.toThrow()
  expect(loadDraft("member-1", open, NOW, broken)).toEqual([])
})
