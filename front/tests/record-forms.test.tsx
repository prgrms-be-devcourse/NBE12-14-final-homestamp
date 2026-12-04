import type { ReactNode } from "react"
import { describe, expect, test, vi } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
import { Dialog, DialogContent } from "../src/components/ui/dialog"
import { type DemoState, type Room } from "../src/data/demo"
import { createDemo } from "./support/demo"
import { endpoints } from "../src/api/endpoints"
import type { ApiRequest } from "../src/api/records"
import type { Account } from "../src/api/auth"
import { ReinviteForm } from "../src/features/room/reinvite-form"
import { InviteForm } from "../src/features/room/invite-form"
import { ConnectForm } from "../src/features/room/connect-form"
import { SHARE_CONSENT_VERSION } from "../src/api/http-invitations"
import { RoomForm } from "../src/features/room/room-form"
import { SettlementItemForm } from "../src/features/settlement/settlement-item-form"
import { InspectionItemForm } from "../src/features/inspection/inspection-item-form"
import { ZONE_PART_ERROR } from "../src/lib/record-commands"
import { MOBILE_PHONE_MESSAGE } from "../src/lib/phone"
import { ApiProvider } from "../src/api"
import { fakeApi, room302, routes } from "./support/fake-server"
import { createHttpApi } from "../src/api/http-api"
import type { HttpRequest } from "../src/api/http-client"

// 입력 창 부품(App.tsx에서 기능별로 옮긴 것): 창마다 확인과 보내는 요청이 그대로인지 봐요.
const inDialog = (ui: ReactNode) =>
  render(
    <Dialog open>
      <DialogContent>{ui}</DialogContent>
    </Dialog>,
  )
const submit = (name: RegExp) =>
  fireEvent.click(screen.getByRole("button", { name }))
const type = (label: string | RegExp, value: string) =>
  fireEvent.change(screen.getByLabelText(label), { target: { value } })
const room = (patch: Partial<Room> = {}): Room => ({
  ...structuredClone(createDemo().rooms[0]),
  connection: "연결 전",
  phone: undefined,
  ...patch,
})
const account: Account = {
  id: "me",
  name: "나",
  email: "me@example.com",
  phone: "01011112222",
} as Account

describe("입력 창 공통 틀", () => {
  test("주민등록번호 형태가 있으면 보내지 않고 안내한다", () => {
    const commit = vi.fn()
    inDialog(
      <SettlementItemForm
        roomId="r1"
        role="임차인"
        commit={commit}
        onCancel={() => {}}
      />,
    )
    type("정산 항목", "900101-1234567")
    type("금액 (원)", "1000")
    type("제안 사유", "사유")
    submit(/제안 보내기/)
    expect(screen.getByRole("alert").textContent).toBe(
      "주민등록번호 형태는 적을 수 없어요.",
    )
    expect(commit).not.toHaveBeenCalled()
  })
})

describe("번호 고쳐 다시 초대(counterpart-phone, #430)", () => {
  const reinvite = (r: Room, commit = vi.fn()) => {
    inDialog(
      <ReinviteForm
        room={r}
        role="임차인"
        sessionPhone="01011112222"
        commit={commit}
        onCancel={() => {}}
      />,
    )
    return commit
  }

  test("잘못된 번호·내 번호·지금 초대한 번호는 막고, 바른 번호와 공유 동의 판만 06 주소로 보낸다", () => {
    const r = room({
      connection: "거절됨",
      creator: "임차인",
      phone: "01033334444",
    })
    const commit = reinvite(r)
    // 거절된 번호로는 다시 초대할 수 없다는 안내
    expect(screen.getByText(/거절한 번호예요/)).toBeTruthy()
    for (const [value, msg] of [
      ["0101234", MOBILE_PHONE_MESSAGE],
      ["01011112222", "내 계정 번호는 상대로 넣을 수 없어요."],
      ["01033334444", "지금 초대한 번호와 같아요. 다른 번호를 넣어 주세요."],
    ]) {
      type("새 휴대폰 번호", value)
      submit(/동의하고 다시 초대/)
      expect(screen.getByRole("alert").textContent).toBe(msg)
    }
    expect(commit).not.toHaveBeenCalled()
    type("새 휴대폰 번호", "010-5555-6666")
    submit(/동의하고 다시 초대/)
    const [request, , update] = commit.mock.calls[0] as [
      ApiRequest,
      string,
      (d: DemoState) => void,
    ]
    expect(request.path).toBe(endpoints.counterpartPhone(r.id))
    expect(request.body).toEqual({
      phone: "01055556666",
      consentVersion: SHARE_CONSENT_VERSION,
    })
    // 목업 호실은 화면이 대신 바꿔요: 새 번호로 초대됨, 옛 링크는 무효, 새 링크 하나
    const d = { ...createDemo(), rooms: [structuredClone(r)] }
    d.rooms[0].inviteLinks = [{ id: "old", issuedAt: "2026-11-01" }]
    update(d)
    expect(d.rooms[0].connection).toBe("초대됨")
    expect(d.rooms[0].phone).toBe("01055556666")
    expect(d.rooms[0].inviteLinks?.[0].invalidatedAt).toBeTruthy()
    expect(
      d.rooms[0].inviteLinks?.filter((l) => !l.invalidatedAt),
    ).toHaveLength(1)
  })

  test("서버 호실은 가린 번호만 보여 주고, 같은 번호 판단은 서버에 맡기며 화면 기록은 바꾸지 않는다", () => {
    const r = room({
      connection: "초대됨",
      creator: "임차인",
      server: {
        mySide: "TENANT",
        counterpartStatus: "INVITED",
        joinedAway: false,
        counterpartMaskedPhone: "010-****-4444",
      },
    })
    const commit = reinvite(r)
    expect(
      screen.getByText(/지금 초대한 번호 · 010-\*\*\*\*-4444/),
    ).toBeTruthy()
    expect(screen.queryByText(/거절한 번호예요/)).toBeNull()
    type("새 휴대폰 번호", "01066667777")
    submit(/동의하고 다시 초대/)
    const [request, , update] = commit.mock.calls[0] as [
      ApiRequest,
      string,
      (d: DemoState) => void,
    ]
    expect(request.path).toBe(endpoints.counterpartPhone(r.id))
    const d = { ...createDemo(), rooms: [structuredClone(r)] }
    update(d)
    expect(d.rooms[0].connection).toBe("초대됨")
    expect(d.rooms[0].phone).toBe(r.phone)
  })
})

describe("초대", () => {
  test("번호를 넣으면 06 초대 주소로 번호와 동의를 보낸다", () => {
    const commit = vi.fn()
    const toast = vi.fn()
    const r = room()
    inDialog(
      <InviteForm
        room={r}
        role="임차인"
        sessionPhone="01011112222"
        commit={commit}
        toast={toast}
        onCancel={() => {}}
      />,
    )
    type(/휴대폰 번호/, "01011112222")
    submit(/동의하고 보여 주기/)
    expect(screen.getByRole("alert").textContent).toBe(
      "내 계정 번호는 상대로 넣을 수 없어요.",
    )
    type(/휴대폰 번호/, "01055556666")
    submit(/동의하고 보여 주기/)
    const [request] = commit.mock.calls[0] as [ApiRequest]
    expect(request.path).toBe(endpoints.invite(r.id))
    expect(request.body).toEqual({
      phone: "01055556666",
      consentVersion: SHARE_CONSENT_VERSION,
    })
    expect(toast).toHaveBeenCalledTimes(1)
  })
})

// 법정동 찾기(06 4-3 GET /api/regions/search): 이 시험에서 쓰는 동 하나만 답해요
const regionSearch = (method: string, path: string) =>
  method === "GET" && path.startsWith("/api/regions/search")
    ? [
        {
          code: "1144012400",
          sido: "서울특별시",
          sigungu: "마포구",
          dong: "연남동",
        },
      ]
    : undefined

describe("호실 만들기", () => {
  test("주소(법정동)·선택 번호가 틀리면 막고, 맞으면 호실 주소로 보낸 뒤 만든 호실로 간다", async () => {
    const send = vi.fn().mockResolvedValue({ id: "new-room" })
    const onCreated = vi.fn()
    inDialog(
      <ApiProvider api={fakeApi(routes(room302, regionSearch))}>
        <RoomForm
          account={account}
          initialSide="임대인"
          send={send}
          onCreated={onCreated}
          onCancel={() => {}}
        />
      </ApiProvider>,
    )
    type("호실 별칭", "302호")
    submit(/만들기/)
    expect(screen.getByRole("alert").textContent).toBe(
      "주소를 동까지 골라 주세요.",
    )
    // 동 이름으로 찾아 고르면 법정동 코드가 들어가요(06 4-3, decisions 2026-11-13)
    type("주소 · 시·구·동까지", "연남")
    fireEvent.click(screen.getByRole("button", { name: /^찾기$/ }))
    fireEvent.click(
      await screen.findByRole("button", { name: /서울특별시 마포구 연남동/ }),
    )
    type(/세입자 휴대폰 번호/, "0101")
    submit(/만들기/)
    expect(screen.getByRole("alert").textContent).toBe(
      `선택 전화번호: ${MOBILE_PHONE_MESSAGE}`,
    )
    type(/세입자 휴대폰 번호/, "01055556666")
    submit(/만들기/)
    const [request, by] = send.mock.calls[0] as [ApiRequest, string]
    expect(request.path).toBe(endpoints.rooms)
    // 서버 모양(06 4-3): 쪽은 TENANT·LANDLORD, 상대 번호는 숫자만 counterpartPhone으로 보내요(서버가 NUMBER_ONLY로 저장, #406)
    expect(request.body).toEqual({
      side: "LANDLORD",
      regionCode: "1144012400",
      alias: "302호",
      moveInDate: undefined,
      counterpartPhone: "01055556666",
    })
    expect(by).toBe("임대인")
    // 목업은 넣은 번호를 호실의 기준 연락처로 저장해요
    const update = send.mock.calls[0][3] as (d: DemoState) => void
    const d = { rooms: [] as Room[] } as DemoState
    update(d)
    expect(d.rooms[0]).toMatchObject({
      phone: "01055556666",
      creator: "임대인",
    })
    // 서버처럼 기본 부위 29개를 그 호실의 부위로 복사해요(ROOM-1a)
    expect(d.roomParts?.[d.rooms[0].id]).toHaveLength(29)
    await vi.waitFor(() => expect(onCreated).toHaveBeenCalledWith("new-room"))
  })

  test("HTTP에서도 상대 번호 칸을 보여 주고 바로 초대되지 않는다고 안내한다", () => {
    const http = createHttpApi((async () => []) as unknown as HttpRequest)
    inDialog(
      <ApiProvider api={http}>
        <RoomForm
          account={account}
          initialSide="임차인"
          send={vi.fn()}
          onCreated={() => {}}
          onCancel={() => {}}
        />
      </ApiProvider>,
    )
    // 서버가 만들 때 상대 번호를 받아 NUMBER_ONLY로 저장해요(06 4-3, #406). 문자는 초대할 때 나가요
    expect(screen.getByLabelText(/집주인 휴대폰 번호 · 선택/)).toBeTruthy()
    expect(
      screen.getByText(
        "번호를 넣어도 바로 초대되지 않아요. 초대할 때 이 번호를 써요.",
      ),
    ).toBeTruthy()
  })
})

describe("정산 항목", () => {
  test("금액이 한도를 넘으면 막고, 맞으면 정산 항목 주소로 보낸다(기본 방향 차감)", () => {
    const commit = vi.fn()
    inDialog(
      <SettlementItemForm
        roomId="r1"
        role="임대인"
        commit={commit}
        onCancel={() => {}}
      />,
    )
    type("정산 항목", "관리비")
    type("제안 사유", "퇴거 월")
    type("금액 (원)", "999999999999")
    submit(/제안 보내기/)
    expect(screen.getByRole("alert").textContent).toBe(
      "금액은 0 이상의 정수로 입력해 주세요.",
    )
    type("금액 (원)", "30000")
    submit(/제안 보내기/)
    const [request] = commit.mock.calls[0] as [ApiRequest]
    expect(request.path).toBe(endpoints.settlementAction("r1", "items"))
    // 06 4-8 items 본문: {direction(DEDUCT·ADD), category, amount, reason}
    expect(request.body).toEqual({
      direction: "DEDUCT",
      category: "관리비",
      amount: 30000,
      reason: "퇴거 월",
    })
  })
})

describe("점검 기록", () => {
  test("구역·부위를 고르지 않으면 보내지 않는다", async () => {
    const commit = vi.fn()
    inDialog(
      <ApiProvider api={fakeApi(room302)} accountId="dev-tenant">
        <InspectionItemForm
          kind="in"
          room={room()}
          role="임차인"
          commit={commit}
          onCancel={() => {}}
        />
      </ApiProvider>,
    )
    expect(screen.getByText("입주 당시 기록 남기기")).toBeTruthy()
    await screen.findByRole("combobox", { name: "구역" })
    submit(/기록 남기기/)
    expect(screen.getByRole("alert").textContent).toBe(ZONE_PART_ERROR)
    expect(commit).not.toHaveBeenCalled()
  })

  // 고르기 칸(Base UI Select)은 jsdom에서 클릭으로 고르지 않아 키보드로 골라요
  const choose = async (label: string, option: string) => {
    const box = await screen.findByRole("combobox", { name: label })
    if (box.getAttribute("aria-expanded") !== "true") fireEvent.click(box)
    const o = await screen.findByRole("option", { name: option })
    o.focus()
    fireEvent.keyDown(o, { key: "Enter" })
    await vi.waitFor(() =>
      expect(screen.getByRole("combobox", { name: label }).textContent).toMatch(
        option,
      ),
    )
  }

  test("HTTP에서는 제목 칸 없이 부위·설명·사진만 서버 점검 주소로 보낸다(상대가 작성 중에 더해도 서버가 정함)", async () => {
    const parts = {
      asOf: null,
      parts: [
        {
          id: "part-ceiling",
          zone: "욕실",
          name: "천장",
          enabled: true,
          hidden: false,
          toggleable: false,
        },
      ],
    }
    const http = createHttpApi((async (_m: string, path: string) =>
      path === endpoints.roomParts("302") ? parts : []) as HttpRequest)
    const commit = vi.fn()
    inDialog(
      <ApiProvider api={http} accountId="dev-tenant">
        <InspectionItemForm
          kind="in"
          room={room({
            id: "302",
            moveIn: {
              author: "임대인",
              status: "작성 중",
              server: {
                id: "insp-1",
                availableActions: ["items"],
                lockedAt: null,
                lockReason: null,
                counterpartCanRequestAt: "2026-12-01T00:00:00Z",
                asOf: null,
              },
            },
          })}
          role="임차인"
          commit={commit}
          onCancel={() => {}}
        />
      </ApiProvider>,
    )
    await choose("구역", "욕실")
    await choose("부위", "천장")
    fireEvent.click(screen.getByRole("checkbox"))
    expect(screen.queryByLabelText("기록 제목")).toBeNull()
    type("상태 설명 · 필수", "천장에 물 자국이 있어요")
    type(/사진 메모/, "왼쪽 모서리")
    submit(/기록 남기기/)

    expect(screen.queryByRole("alert")).toBeNull()
    const [request, text] = commit.mock.calls[0] as [ApiRequest, string]
    expect(request).toEqual({
      path: endpoints.inspectionAction("insp-1", "items"),
      body: {
        roomPartId: "part-ceiling",
        description: "천장에 물 자국이 있어요\n\n사진 메모: 왼쪽 모서리",
      },
      photos: [],
      // 창 하나의 키(다시 보내도 서버가 같은 항목으로 알아봄, 06 4-0)
      idempotencyKey: expect.stringMatching(/-i$/),
    })
    expect(text).toMatch(/^입주 점검 · 욕실 · 천장 등록/)
  })

  // #405 리뷰: 사진 올리기·항목 저장을 기다리는 동안 다시 보내면 같은 하자가 두 번 남아요
  test("보내는 동안은 [기록 남기기]를 막고, 실패하면 쓴 내용을 둔 채 다시 보낼 수 있다", async () => {
    const parts = {
      asOf: null,
      parts: [
        {
          id: "part-ceiling",
          zone: "욕실",
          name: "천장",
          enabled: true,
          hidden: false,
          toggleable: false,
        },
      ],
    }
    const http = createHttpApi((async (_m: string, path: string) =>
      path === endpoints.roomParts("302") ? parts : []) as HttpRequest)
    let finish!: (ok: boolean) => void
    const commit = vi.fn(
      () => new Promise<boolean>((resolve) => (finish = resolve)),
    )
    inDialog(
      <ApiProvider api={http} accountId="dev-tenant">
        <InspectionItemForm
          kind="out"
          room={room({ id: "302" })}
          role="임차인"
          commit={commit}
          onCancel={() => {}}
        />
      </ApiProvider>,
    )
    await choose("구역", "욕실")
    await choose("부위", "천장")
    type("상태 설명 · 필수", "천장에 금이 있어요")
    const button = () =>
      screen.getByRole("button", { name: /기록 남기기/ }) as HTMLButtonElement

    submit(/기록 남기기/)
    expect(commit).toHaveBeenCalledTimes(1)
    await vi.waitFor(() => expect(button().disabled).toBe(true))
    // 막힌 동안 폼을 다시 보내도(Enter 등) 요청이 더 가지 않아요
    fireEvent.submit(button().closest("form")!)
    expect(commit).toHaveBeenCalledTimes(1)

    finish(false)
    await vi.waitFor(() => expect(button().disabled).toBe(false))
    expect(
      (screen.getByLabelText("상태 설명 · 필수") as HTMLTextAreaElement).value,
    ).toBe("천장에 금이 있어요")
    submit(/기록 남기기/)
    expect(commit).toHaveBeenCalledTimes(2)
    const [again] = commit.mock.calls[1] as unknown as [ApiRequest]
    expect(again.body).toEqual({
      roomPartId: "part-ceiling",
      description: "천장에 금이 있어요",
    })
    // 응답을 못 받고 다시 보내도 같은 키라 서버가 항목을 두 번 만들지 않아요(06 4-0). 연결이 끊긴 사이 앞 요청이
    // 늦게 도착해 하자가 두 번 남았던 일(운영 시험 2026-12-04)
    const [first] = commit.mock.calls[0] as unknown as [ApiRequest]
    expect(again.idempotencyKey).toBeTruthy()
    expect(again.idempotencyKey).toBe(first.idempotencyKey)
  })
})

describe("호실 연결", () => {
  test("초대 번호와 내 번호가 다르면 연결 버튼을 막고 안내한다", () => {
    const shared = room({ phone: "01099998888", creator: "임대인" })
    inDialog(
      <ConnectForm
        sharedRoom={shared}
        role="임차인"
        account={account}
        guest
        db={createDemo()}
        myRooms={[]}
        act={vi.fn()}
        onConnected={() => {}}
        onRejectToOwn={() => {}}
        onReject={() => {}}
        onCancel={() => {}}
      />,
    )
    expect(
      screen.getByText(/초대받은 번호와 내 인증 번호가 달라요/),
    ).toBeTruthy()
    expect(
      (
        screen.getByRole("button", {
          name: /동의하고 연결하기/,
        }) as HTMLButtonElement
      ).disabled,
    ).toBe(true)
  })

  // UX-10: 거절은 되돌릴 수 없어 확인 창을 거쳐요. 취소하면 요청 없이 그대로예요
  test("[제 집이 아니에요]는 확인 창에서 [거절하기]를 눌렀을 때만 거절한다", async () => {
    const shared = room({
      phone: account.phone,
      creator: "임대인",
      connection: "초대됨",
    })
    const onReject = vi.fn(async () => true)
    inDialog(
      <ConnectForm
        sharedRoom={shared}
        role="임차인"
        account={account}
        guest
        db={createDemo()}
        myRooms={[]}
        act={vi.fn()}
        onConnected={() => {}}
        onRejectToOwn={() => {}}
        onReject={onReject}
        onCancel={() => {}}
      />,
    )
    submit(/제 집이 아니에요/)
    expect(onReject).not.toHaveBeenCalled()
    // 패널이 화면 밖에 열려도 바로 보이게 [취소]로 포커스가 옮겨 가요
    await vi.waitFor(() =>
      expect(document.activeElement?.textContent).toBe("취소"),
    )
    expect(screen.getByText(/이 번호로는 다시 초대받을 수 없어요/)).toBeTruthy()
    submit(/^취소$/)
    expect(onReject).not.toHaveBeenCalled()
    expect(screen.queryByText(/이 번호로는 다시 초대받을 수 없어요/)).toBeNull()
    expect(
      screen.getByRole("button", { name: /동의하고 연결하기/ }),
    ).toBeTruthy()

    submit(/제 집이 아니에요/)
    submit(/^거절하기$/)
    await vi.waitFor(() => expect(onReject).toHaveBeenCalledTimes(1))
  })
})
