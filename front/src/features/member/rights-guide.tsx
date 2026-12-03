import { useState } from "react"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"

// 개인정보·권리 요청 안내(OPS-6). 관리자 화면·요청 DB 없이 정적 안내 하나예요.
// 로그인 전·탈퇴한 사람(로그인·가입 화면), 회원(설정 약관 묶음), 링크 손님(링크 보기 화면 아래)이 같은 안내를 봐요.
// 접수 창구 주소는 사용자가 정한 뒤 RIGHTS_CONTACT에 넣어요. 정하기 전에는 문의할 수 있는 것처럼 보이지 않게
// 주소·버튼을 두지 않고 "정해지면 적어요"만 보여요(OPS-6 완료로 보지 않음)
export const RIGHTS_CONTACT: string | null = null

// 스스로 할 수 있는 것과 그 자리(지금 화면에 있는 기능만)
const SELF_SERVICE = [
  ["탈퇴", "설정(내 계정) 맨 아래 [탈퇴]"],
  ["기록 내려받기", "호실 화면의 [기록 내려받기] · 호실마다"],
  ["공유 그만두기", "호실의 공유 칸이나 설정의 공유 내역"],
  // 정정(03 G 고치기, 06 REP-7·SET-4). 화면 말은 '고치기'·'고친 이력'(06 사용자 말 표, '판'은 쓰지 않음).
  // 상대 기록을 고쳐 달라는 따로 된 버튼은 없고, 그 기록에 이견을 남겨요(사실과 달라요)
  [
    "내 기록 고치기",
    "내가 남긴 기록의 [고치기] · 고친 이력은 남아요. 상대가 남긴 기록은 고칠 수 없고, 그 기록에 이견(사실과 달라요)을 남겨요",
  ],
  // PHO-5: 내가 올린 사진만 지울 수 있어요(가리기는 #726·#733에서 없앴어요). 지운 사실은 기록에 남아요
  [
    "개인정보가 보이는 사진 지우기",
    "내가 올린 사진만 · 그 기록의 [사진 관리]에서",
  ],
  // 회원은 설정의 문자 설정(ACC-6)으로도, 문자 링크 화면(NOTI-8a)으로도 돼요
  [
    "문자 그만 받기",
    "설정(내 계정)의 문자 설정, 또는 받은 문자 링크 화면 맨 아래 [문자 그만 받기]",
  ],
] as const

// 스스로 할 수 없어 사람이 처리하는 요청
const BY_REQUEST = [
  "공동 기록의 삭제·처리정지 요구",
  "사진에 찍힌 다른 사람의 삭제 요청",
  "그 밖의 개인정보 문의",
] as const

export function RightsGuideBody() {
  return (
    <div className="space-y-4 text-sm">
      <section aria-labelledby="rights-self" className="space-y-3">
        <h3 id="rights-self" className="m-0 font-semibold text-ink">
          스스로 할 수 있어요
        </h3>
        {/* 모바일에서도 한 열: 할 일 이름을 굵게, 위치는 그 아래 보통 글씨로 */}
        <ul className="m-0 list-none space-y-2.5 p-0">
          {SELF_SERVICE.map(([what, where]) => (
            <li key={what}>
              <strong className="block font-semibold text-ink">{what}</strong>
              <span className="text-sub">{where}</span>
            </li>
          ))}
        </ul>
      </section>
      <section aria-labelledby="rights-request" className="space-y-2">
        <h3 id="rights-request" className="m-0 font-semibold text-ink">
          요청해야 하는 것
        </h3>
        <ul className="m-0 list-disc space-y-1 pl-5">
          {BY_REQUEST.map((x) => (
            <li key={x}>{x}</li>
          ))}
        </ul>
        {RIGHTS_CONTACT ? (
          <p className="m-0">
            접수: {RIGHTS_CONTACT} · 삭제·처리정지 요구는 받은 날부터 10일 안에
            결과를 알려요.
          </p>
        ) : (
          <p className="muted m-0" data-testid="rights-contact-pending">
            접수 창구를 정하고 있어요. 정해지면 이 안내에 적어요.
          </p>
        )}
      </section>
    </div>
  )
}

// 주요 흐름을 막지 않는 아래쪽 보조 링크. 누르면 같은 안내를 창으로 열어요
export function RightsGuideLink({ className }: { className?: string }) {
  const [open, setOpen] = useState(false)
  return (
    <>
      <Button
        type="button"
        variant="link"
        className={className ?? "h-auto p-0 text-[13px] text-sub"}
        onClick={() => setOpen(true)}
      >
        개인정보·권리 요청 안내
      </Button>
      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent className="app-dialog max-h-[85dvh] overflow-y-auto sm:max-w-lg">
          <DialogHeader>
            <DialogTitle>개인정보·권리 요청</DialogTitle>
            <DialogDescription>
              내 정보와 기록에 대해 할 수 있는 일이에요.
            </DialogDescription>
          </DialogHeader>
          <RightsGuideBody />
          <div className="modal-footer">
            <Button
              type="button"
              variant="outline"
              onClick={() => setOpen(false)}
            >
              닫기
            </Button>
          </div>
        </DialogContent>
      </Dialog>
    </>
  )
}
