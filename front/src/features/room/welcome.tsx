import { Plus } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Card, CardContent } from "@/components/ui/card"

// 첫 화면(S-03 빈 화면): 호실 기록이 없을 때는 만들기 하나만 크게
// 받은 초대가 있으면(초대 링크로 가입한 직후 등) 초대 카드가 위에 있어요. 그때는 4단계 안내를 접고 만들기를 낮춰
// 초대받은 호실과 따로 새 호실을 만드는 일이 없게 해요. 만들기는 그대로 둬요(UX-13)
export function Welcome({
  name,
  invitations = 0,
  onCreate,
}: {
  name: string
  invitations?: number
  onCreate: () => void
}) {
  return (
    <div className="welcome">
      <Card className="svc-card">
        <CardContent className="svc-card-body welcome-body">
          <div>
            <p className="eyebrow">시작하기</p>
            <h1 className="welcome-title">{name}님, 환영해요</h1>
            <p className="muted mt-2">
              {invitations > 0
                ? "받은 초대가 있어요. 위의 초대에서 연결하면 초대한 분의 호실 기록을 함께 이어 써요. 다른 집이면 새 호실을 만들어요."
                : "입주 점검부터 수리·퇴거 정산까지 한 호실에 이어 기록해요. 혼자 시작할 수도 있어요."}
            </p>
          </div>
          {invitations === 0 && (
            <ol className="welcome-steps">
              {[
                ["새 호실 만들기", "임차인/임대인 선택 후 호실 등록"],
                ["입주 점검", "부위별 사진 기록 및 기준 잠금"],
                ["하자 · 수리", "하자 기록과 수리비 합의 분리 관리"],
                ["퇴거 · 정산", "입주·퇴거 비교 후 보증금 정산"],
              ].map(([t, d], i) => (
                <li key={t}>
                  <span aria-hidden>{i + 1}</span>
                  <div>
                    <strong>{t}</strong>
                    <small>{d}</small>
                  </div>
                </li>
              ))}
            </ol>
          )}
          <div className="welcome-cta">
            <Button
              size={invitations > 0 ? "default" : "lg"}
              variant={invitations > 0 ? "outline" : "default"}
              className="w-full sm:w-auto"
              onClick={onCreate}
            >
              <Plus />새 호실 만들기
            </Button>
          </div>
        </CardContent>
      </Card>
    </div>
  )
}
