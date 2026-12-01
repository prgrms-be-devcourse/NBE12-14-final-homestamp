import { LongText } from "@/components/common/long-text"
import type { Role } from "@/data/demo"
import { monthDay, sideText } from "@/lib/words"

export interface SupplementNote {
  // 덧붙인 설명. 사진만 보충했으면 빈 글자예요
  text: string
  // 보충한 시각(ISO)
  at: string
}

// 서버 값은 ISO 시각이에요. 응답을 다시 받기 전 화면이 잠깐 붙인 값은 이미 화면 글자라 그대로 써요
const dayOf = (at: string) => (Number.isNaN(Date.parse(at)) ? at : monthDay(at))

// [보충하고 다시 확인 요청]으로 기록한 쪽이 덧붙인 설명을 보여 줘요(06 4-6·4-7 supplements, #728).
// 보충은 늘 기록한 쪽이 해서 by는 기록한 쪽이에요. 사진은 기록 사진 묶음에 함께 붙어 있어요
export function SupplementNotes({
  notes,
  by,
}: {
  notes?: readonly SupplementNote[]
  by: Role
}) {
  if (!notes?.length) return null
  return (
    <div className="mt-2 space-y-2">
      {notes.map((n, i) => (
        <div
          key={`${n.at}-${i}`}
          className="rounded-xl border border-line bg-white/70 px-3 py-2 text-sm"
        >
          <small className="block text-muted-foreground">
            {sideText(by)} 보충 · <time dateTime={n.at}>{dayOf(n.at)}</time>
          </small>
          {n.text ? (
            <LongText text={n.text} more="보충 설명 펼치기" />
          ) : (
            <p className="text-muted-foreground">사진을 더했어요</p>
          )}
        </div>
      ))}
    </div>
  )
}
