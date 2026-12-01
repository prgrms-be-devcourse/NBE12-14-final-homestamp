import { ArrowRight, Link2 } from "lucide-react"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Card } from "@/components/ui/card"
import { Empty, Logo } from "@/components/common/blocks"
import type { Account } from "@/api/auth"
import type { Room } from "@/data/demo"
import { isSettlementInvitation } from "@/lib/workflows"

// 받은 초대(호실 연결·퇴거 정산 확인)를 연결 전에 여는 화면. 기록 한 건 공유 데모(수리·점검·부위 사진)는 지웠어요(#225).
// 가입 전 링크로 기록을 읽는 화면은 /l·/r/(LinkViewPage)이에요.
export type SharedKind = "invite" | "settlement"

export function SharePage({
  account,
  sharedKind,
  sharedRoom,
  onHome,
  onConnect,
  onRequireAuth,
}: {
  account: Account | null
  sharedKind: SharedKind
  sharedRoom?: Room
  onHome: () => void
  onConnect: () => void
  onRequireAuth: () => void
}) {
  return (
    <div className="guest-shell">
      <header>
        <Logo />
        <div className="flex items-center gap-2">
          <Badge variant="secondary">
            {account ? "로그인됨 · 호실 연결 전" : "읽기 전용 · 비회원"}
          </Badge>
          {account ? (
            <Button size="sm" variant="ghost" onClick={onHome}>
              내 홈으로
            </Button>
          ) : (
            <Button size="sm" variant="outline" onClick={onRequireAuth}>
              로그인
            </Button>
          )}
        </div>
      </header>
      <div className="guest-banner">
        <Link2 size={22} />
        <div>
          <h1>
            {sharedKind === "invite" ? "호실 연결 초대" : "퇴거 정산 확인 요청"}
          </h1>
          <p>
            이 링크에 지정된 기록 한 건만 표시합니다. 다른 점검·수리 기록과 호실
            전체 기록은 공개되지 않아요.
          </p>
        </div>
      </div>
      {sharedKind === "settlement" ? (
        sharedRoom && isSettlementInvitation(sharedRoom) ? (
          <Card className="guest-cta">
            <h2>퇴거 정산 확인 요청이 있어요</h2>
            <p>정산 금액과 항목은 가입하고 호실에 연결한 뒤에 볼 수 있어요.</p>
            {account ? (
              <Button onClick={onConnect}>
                호실 연결 확인
                <ArrowRight />
              </Button>
            ) : (
              <Button onClick={onRequireAuth}>
                가입하고 확인하기
                <ArrowRight />
              </Button>
            )}
          </Card>
        ) : (
          <Empty text="유효하지 않은 정산 초대 링크예요." />
        )
      ) : sharedRoom?.status === "거주 중" &&
        sharedRoom.connection !== "거절됨" ? (
        <>
          <Card className="guest-cta">
            <h2>연결한 뒤 기록에 응답할 수 있어요</h2>
            <p>
              가입·로그인만으로 호실 전체가 열리지는 않습니다. 초대 번호 확인과
              명시적인 연결 수락을 마쳐야 해요.
            </p>
            {account ? (
              <Button onClick={onConnect}>
                호실 연결 확인
                <ArrowRight />
              </Button>
            ) : (
              <Button onClick={onRequireAuth}>
                가입·로그인하고 연결하기
                <ArrowRight />
              </Button>
            )}
          </Card>
        </>
      ) : (
        <Empty text="공유되지 않았거나 유효하지 않은 기록입니다." />
      )}
      <p className="guest-foot">
        이 기록 한 건만 보여요. 열어 봐도 확인이나 합의가 아니에요.{" "}
      </p>
    </div>
  )
}
