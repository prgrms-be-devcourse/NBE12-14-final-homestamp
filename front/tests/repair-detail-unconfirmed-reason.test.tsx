import { render, screen } from "@testing-library/react"
import { describe, expect, test } from "vitest"
import { RepairDetail } from "@/features/repair/repair-detail"
import type { Role } from "@/data/demo"
import { createDemo } from "./support/demo"

// 수리 상세 하자 칸의 '확인 없음'은 서버가 미확인 때 정한 이유(06 4-6 defect.soloReason)로 말해요(03 1-4 "연결 전 상대", #868).
// 연결 전이었으면 "72시간 경과" 대신 "당시 연결 전이었어요", 연결한 상대가 답하지 않았으면 기존 "72시간 경과" 그대로이고 양쪽이 같은 말을 봐요
function renderDetail(role: Role, ackSoloReason?: string) {
  const { repairs, rooms } = createDemo()
  render(
    <RepairDetail
      r={{
        ...repairs[0],
        ack: "상대 미확인",
        ...(ackSoloReason ? { ackSoloReason } : {}),
      }}
      room={rooms[0]}
      role={role}
      events={[]}
      onBack={() => {}}
      backLabel="수리 기록"
      gallery={null}
      description={null}
      corrections={null}
      payments={null}
      money={null}
      progress={null}
      causes={null}
      timeline={null}
    />,
  )
}

describe("수리 상세 하자 칸의 확인 없음 이유", () => {
  test.each<Role>(["임대인", "임차인"])(
    "연결 전이었으면 %s도 당시 연결 전이었다고 보고 72시간을 말하지 않아요",
    (role) => {
      renderDetail(role, "NOT_CONNECTED")
      expect(screen.getByText("확인 없음 · 당시 연결 전이었어요")).toBeTruthy()
      expect(screen.queryByText("확인 없음 · 72시간 경과")).toBeNull()
    },
  )

  test.each(["UNCONFIRMED", undefined, "FUTURE_REASON"])(
    "연결한 상대가 답하지 않았거나 이유가 없는 이전 서버·모르는 값(%s)이면 기존 72시간 경과예요",
    (reason) => {
      renderDetail("임대인", reason)
      expect(screen.getByText("확인 없음 · 72시간 경과")).toBeTruthy()
    },
  )
})
