import { expect, test } from "vitest"
import { afterPhotoHint } from "../src/lib/repair-rules"

// OBS-1: 수리 후 사진은 선택이에요(v0.3). 서버가 보장하지 않는 "필요해요"·"해야"를 쓰지 않아요
test("수리 후 사진 안내는 권장으로만 말한다", () => {
  for (const alone of [true, false]) {
    const text = afterPhotoHint(alone)
    expect(text).toMatch(/수리 전과 비교하기/)
    expect(text).not.toMatch(/필요해요|해야|이상이/)
  }
  expect(afterPhotoHint(true)).not.toMatch(/상대/)
  expect(afterPhotoHint(false)).toMatch(/상대도 수리 결과를 확인하기 쉬워요/)
})
