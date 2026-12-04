import { Link2 } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Panel, Status } from "@/components/common/blocks"
import { maskPhone } from "@/lib/phone"
import { other, type Role, type Room } from "@/data/demo"
import { activeInviteLinks } from "@/lib/workflows"
import { sideText } from "@/lib/words"
import type { RoomAction } from "@/api/actions"
import { READY } from "@/api/connected"
import { NotReady } from "@/components/common/not-ready"

// 연결 화면: 호실의 두 사람(초대·번호·연결 상태). 버튼은 호실의 availableActions로만 그려요.
export function ConnectionPage({
  room,
  role,
  readOnly,
  sessionPhone,
  roomHas,
  open,
}: {
  room: Room
  role: Role
  readOnly: boolean
  sessionPhone: string
  roomHas: (a: RoomAction) => boolean
  open: (m: "invite" | "reinvite") => void
}) {
  // 서버 호실은 상대 번호를 가린 모양으로만 줘요(06 4-3 counterpartMaskedPhone, 내가 만든 측일 때만)
  const masked = room.server?.counterpartMaskedPhone ?? undefined
  const { mine, theirs } = cardStatus(room)
  return (
    <Panel title="상대 연결">
      <div className="connection-flow">
        <div className="person-card">
          <span className="avatar">나</span>
          <h3>{sideText(role)} (나)</h3>
          <Status>{mine}</Status>
          <p>인증한 휴대폰 · {maskPhone(sessionPhone)}</p>
        </div>
        <div className="connection-line" aria-hidden>
          <Link2 size={24} />
        </div>
        <div className="person-card">
          <span className="avatar counterpart">상대</span>
          <h3>{sideText(other(role))}</h3>
          <Status>{theirs}</Status>
          <p>
            {theirs === "상대 탈퇴"
              ? "탈퇴한 계정 · 함께 남긴 기록은 그대로 남아요"
              : room.connection === "연결됨"
                ? "휴대폰 인증 후 연결된 계정"
                : "가입 · 연결 확인 전"}
          </p>
          {masked && room.server?.counterpartStatus === "NUMBER_ONLY" && (
            <p className="muted">저장한 번호 · {masked}</p>
          )}
        </div>
      </div>
      {!readOnly && (
        <>
          <NotReady
            ready={READY.invite()}
            note="상대 초대·번호 고치기는 아직 준비 중이에요."
          >
            <div className="actions">
              {roomHas("invite") && (
                <Button onClick={() => open("invite")}>
                  <Link2 size={15} aria-hidden />
                  상대 초대하기
                </Button>
              )}
              {/* 초대됨·거절됨 자리의 번호 고쳐 다시 초대(06 4-3 counterpart-phone, #430). 서버가 행동을 줄 때만 보여요 */}
              {roomHas("counterpart-phone") && (
                <Button onClick={() => open("reinvite")}>
                  <Link2 size={15} aria-hidden />
                  {room.connection === "거절됨"
                    ? "번호 고쳐 다시 초대"
                    : "번호 고치기 · 다시 초대"}
                </Button>
              )}
            </div>
          </NotReady>
          <div className="mt-4 space-y-1.5 empty:hidden">
            {room.connection === "거절됨" && room.creator === role && (
              <p className="muted">
                상대가 거절한 번호예요. 번호를 고쳐 다시 초대해 주세요.
              </p>
            )}
            {(room.inviteLinks?.length ?? 0) > 0 && (
              <p className="muted">
                초대 링크 열람{" "}
                {activeInviteLinks(room).reduce(
                  (n, l) => n + (l.views || 0),
                  0,
                )}
                회
              </p>
            )}
            {room.connection === "초대됨" && (
              <p className="muted">
                초대 번호 {masked ?? maskPhone(room.phone || "")}
              </p>
            )}
          </div>
        </>
      )}
    </Panel>
  )
}

// 두 카드에 각자 자기 상태만 붙여요. 호실 한 줄(connectionText)은 "내가 그만둠"을 먼저 보여 줘서 상대 카드에 쓰면
// 내가 그만둔 사실이 상대 칸에 붙어요. 공유 중단이 하나라도 있으면 "연결됨(함께 보는 중)"을 쓰지 않아요(03 6-6 9번, 양방향).
// 그만두지 않은 쪽은 "공유 유지": 자리 상태가 그만둠이 아니라는 사실만 말해요(서로 보인다는 뜻이 아님)
// 상대가 그만둔 것은 서버가 상태로만 알려요(SharingHistory, 시각은 주지 않음). 새 값을 만들지 않고 받은 상태만 나눠 그려요
function cardStatus(room: Room): { mine: string; theirs: string } {
  const s = room.server
  const iStopped = s?.myStatus === "SHARING_STOPPED"
  const left = room.counterpartLeft || s?.counterpartStatus === "WITHDRAWN"
  const theyStopped = !left && s?.counterpartStatus === "SHARING_STOPPED"
  const stopped = iStopped || theyStopped
  const mine = iStopped ? "공유 그만둠" : stopped ? "공유 유지" : "연결됨"
  const theirs = left
    ? "상대 탈퇴"
    : theyStopped
      ? "상대가 공유 그만둠"
      : stopped && room.connection === "연결됨"
        ? "공유 유지"
        : room.connection
  return { mine, theirs }
}
