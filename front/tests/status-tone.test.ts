import { describe, expect, test } from "vitest"
import { statusTone } from "../src/lib/plain-words"

// 호실 단계와 함께 기록 멈춤을 색으로 나눠요(12/3 사용자 화면 테스트).
// 거주 중은 남색(진행 중), 거주 종료는 보라, 정산 완료는 초록. 공유 그만둠·상대 탈퇴는 회색 채움
describe("statusTone 호실 단계·연결 상태", () => {
  test("호실 단계 세 가지가 서로 다른 색이에요", () => {
    expect(statusTone("거주 중")).toBe("progress")
    expect(statusTone("거주 종료")).toBe("ended")
    expect(statusTone("정산 완료")).toBe("done")
  })

  test("함께 기록이 멈춘 상태는 회색 채움이에요", () => {
    expect(statusTone("공유 그만둠")).toBe("halted")
    expect(statusTone("상대가 공유 그만둠")).toBe("halted")
    expect(statusTone("상대 탈퇴")).toBe("halted")
  })

  test("글 전체가 그 값일 때만 골라요", () => {
    expect(statusTone("거주 종료 요청")).toBe("progress")
    expect(statusTone("거주 종료 · 답을 기다려요")).toBe("wait")
  })

  test("거절됨은 탓처럼 보이지 않게 색을 따로 두지 않아요", () => {
    expect(statusTone("거절됨")).toBe("progress")
  })
})
