import type { AnswerChoice } from "@/api/answers"

// 확인 카드에서 고르고 보내지 않은 것(03 1-4 "보내기 전에는 답이 아니다", 06 NOTI-7d).
// 그 기기에만 24시간(respond.draft.ttl), 계정마다 따로 남기고 로그아웃하면 지워요. 사진·금액은 담지 않아요(고른 답·사유·멱등 키만).
// 저장소를 쓸 수 없는 브라우저(사생활 보호 창 등)에서는 남기지 않고 조용히 넘어가요.

export const DRAFT_TTL_MS = 24 * 36e5
const PREFIX = "homestamp.answer-draft."

interface Stored {
  savedAt: number
  choices: AnswerChoice[]
}

type Storage = Pick<
  globalThis.Storage,
  "getItem" | "setItem" | "removeItem"
> & {
  readonly length: number
  key(index: number): string | null
}

const defaultStorage = (): Storage | undefined => {
  try {
    return globalThis.localStorage
  } catch {
    return undefined
  }
}

const keyOf = (accountId: string) => PREFIX + accountId

// 고른 것을 남겨요. 고른 것이 없으면 지워요
export function saveDraft(
  accountId: string,
  choices: readonly AnswerChoice[],
  now = Date.now(),
  storage = defaultStorage(),
) {
  if (!storage) return
  try {
    if (!choices.length) storage.removeItem(keyOf(accountId))
    else
      storage.setItem(
        keyOf(accountId),
        JSON.stringify({
          savedAt: now,
          choices: [...choices],
        } satisfies Stored),
      )
  } catch {
    // 저장소가 가득 찼거나 막혔으면 남기지 않아요(보내지 않은 건은 "답할 것"에 그대로 있어 놓치지 않음)
  }
}

const isChoice = (v: unknown): v is AnswerChoice => {
  if (!v || typeof v !== "object") return false
  const c = v as Record<string, unknown>
  return (
    typeof c.requestId === "string" &&
    typeof c.idempotencyKey === "string" &&
    (c.answer === "ACK" ||
      c.answer === "NEED_MORE" ||
      c.answer === "DISPUTE") &&
    (c.reason === undefined || typeof c.reason === "string")
  )
}

// 남긴 것을 읽어요. 24시간이 지났으면 지우고, 그사이 다른 곳에서 답했거나 닫힌 건(지금 카드에 없는 요청)은 빼요
export function loadDraft(
  accountId: string,
  openRequestIds: ReadonlySet<string>,
  now = Date.now(),
  storage = defaultStorage(),
): AnswerChoice[] {
  if (!storage) return []
  try {
    const raw = storage.getItem(keyOf(accountId))
    if (!raw) return []
    const stored = JSON.parse(raw) as Partial<Stored>
    if (
      typeof stored.savedAt !== "number" ||
      now - stored.savedAt >= DRAFT_TTL_MS ||
      !Array.isArray(stored.choices)
    ) {
      storage.removeItem(keyOf(accountId))
      return []
    }
    return stored.choices
      .filter(isChoice)
      .filter((c) => openRequestIds.has(c.requestId))
  } catch {
    return []
  }
}

export function clearDraft(accountId: string, storage = defaultStorage()) {
  try {
    storage?.removeItem(keyOf(accountId))
  } catch {
    // 지우지 못해도 24시간 뒤 읽을 때 지워져요
  }
}

// 로그아웃 때 이 기기에 남은 모든 계정의 고른 것을 지워요
export function clearAllDrafts(storage = defaultStorage()) {
  if (!storage) return
  try {
    const keys: string[] = []
    for (let i = 0; i < storage.length; i++) {
      const k = storage.key(i)
      if (k?.startsWith(PREFIX)) keys.push(k)
    }
    keys.forEach((k) => storage.removeItem(k))
  } catch {
    // 위와 같음
  }
}
