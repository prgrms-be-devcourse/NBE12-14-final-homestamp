import { describe, expect, test } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import { ApiProvider } from "../src/api"
import { createHttpApi } from "../src/api/http-api"
import { endpoints } from "../src/api/endpoints"
import type { SentRequestBody } from "../src/api/sent-requests"
import { SentRequestsProvider } from "../src/components/common/sent-line"
import { InspectionSentLine } from "../src/features/inspection/inspection-sent-line"
import type { InspectionSession } from "../src/data/demo"
import { fakeServer } from "./support/fake-server"

// 점검 화면의 통지 상태 한 줄(06 NOTI-4a·6b, #736). 줄의 말·다시 보내기 규칙은 sent-requests.test가 보고,
// 여기서는 점검 확인 요청(INSPECTION_CONFIRM, 대상 = 그 점검)만 골라 그리는지 봐요
const ROOM = "room-1"
const MOVE_IN = "insp-in"
const MOVE_OUT = "insp-out"

const sent = (patch: Partial<SentRequestBody>): SentRequestBody => ({
  requestId: "req",
  kind: "INSPECTION_CONFIRM",
  target: { kind: "INSPECTION", id: MOVE_IN },
  status: "WAITING",
  line: "DELIVERED",
  renotified: false,
  remainingUntil: null,
  remainingEstimated: false,
  resend: null,
  history: [],
  ...patch,
})
const LIST = [
  sent({ requestId: "in", line: "FAILED", resend: "n-in" }),
  sent({
    requestId: "out",
    target: { kind: "INSPECTION", id: MOVE_OUT },
    line: "VIEWED",
  }),
  // 점검 항목 고친 내용은 이 줄이 아니에요(아직 HTTP 점검 화면에 없음)
  sent({
    requestId: "item",
    kind: "CORRECTION_CONFIRM",
    target: { kind: "INSPECTION_ITEM", id: "item-1" },
    line: "SOON",
  }),
]
const session = (id?: string) =>
  ({
    author: "임차인",
    status: "확인 요청",
    startedAt: "2026-11-20",
    ...(id ? { server: { id } } : {}),
  }) as InspectionSession

function setup(s: InspectionSession | undefined, enabled = true) {
  const server = fakeServer((method, path) =>
    method === "GET" && path === endpoints.sentRequests(ROOM)
      ? LIST
      : undefined,
  )
  render(
    <ApiProvider api={createHttpApi(server.request)} accountId="m1">
      <SentRequestsProvider roomId={ROOM} enabled={enabled}>
        <InspectionSentLine session={s} />
      </SentRequestsProvider>
    </ApiProvider>,
  )
  return server
}
const lines = () => screen.queryAllByRole("button", { name: /알림 이력/ })

describe("점검 화면의 통지 상태 한 줄", () => {
  test("입주 점검은 그 점검의 확인 요청 한 줄과 [다시 보내기]만 보여요", async () => {
    setup(session(MOVE_IN))
    await screen.findByRole("button", { name: /문자 전달을 확인하지 못했어요/ })
    expect(lines()).toHaveLength(1)
    expect(screen.getByRole("button", { name: "다시 보내기" })).toBeTruthy()
  })

  test("퇴거 점검도 같은 줄을 자기 점검 ID로 보여요", async () => {
    setup(session(MOVE_OUT))
    await screen.findByRole("button", { name: /열어 봤어요/ })
    expect(lines()).toHaveLength(1)
    expect(screen.queryByRole("button", { name: "다시 보내기" })).toBeNull()
  })

  test("서버 점검 ID가 없으면(아직 받지 못함·시작 전) 줄이 없어요", async () => {
    const server = setup(session())
    await waitFor(() => expect(server.calls).toHaveLength(1))
    expect(lines()).toHaveLength(0)
    setup(undefined)
    expect(lines()).toHaveLength(0)
  })

  test("회원이 보는 화면이 아니면 목록을 읽지 않고 줄도 없어요", async () => {
    const server = setup(session(MOVE_IN), false)
    await Promise.resolve()
    expect(server.calls).toHaveLength(0)
    expect(lines()).toHaveLength(0)
  })
})
