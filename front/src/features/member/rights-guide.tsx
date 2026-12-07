import { Logo } from "@/components/common/blocks"
import { RIGHTS_CONTACT, RIGHTS_PATH } from "@/lib/rights-path"
import { PrivacyNoticePoints } from "@/features/member/terms-blocks"
import { TrialNotice } from "@/features/member/trial-notice"

// 개인정보·권리 요청 안내(OPS-6). 관리자 화면·요청 DB 없이 정적 안내 하나예요.
// 공개 주소 /rights 한 곳에 두고, 로그인·가입 화면, 설정 약관 묶음, 링크 보기 화면 아래 링크가 모두 여기로 와요.
// 로그인 전·탈퇴한 사람·링크 손님·사진 속 다른 사람도 주소만으로 볼 수 있어요. 이 화면은 서버에서 아무것도 불러오지 않아요
// (회원·호실·링크 토큰 없음). 문의 경로에 토큰이나 사람·호실 정보를 넣지 않아요.
// 접수 창구 주소는 사용자가 정한 뒤 RIGHTS_CONTACT(lib/rights-path)에 넣어요. 정하기 전에는 문의할 수 있는 것처럼 보이지 않게
// 주소·버튼을 두지 않고 "정해지면 적어요"만 보여요(OPS-6 완료로 보지 않음)

// 스스로 할 수 있는 것과 그 자리(지금 화면에 있는 기능만)
const SELF_SERVICE = [
  ["탈퇴", "설정(내 계정) 맨 아래 [탈퇴]"],
  ["기록 내려받기", "호실 화면의 [기록 내려받기] · 호실마다"],
  ["공유 그만두기", "호실의 공유 칸이나 설정의 공유 내역"],
  // 정정(03 G 고치기, 06 REP-7·SET-4). 화면 말은 '고치기'·'고친 이력'(06 사용자 말 표, '판'은 쓰지 않음).
  // 상대 기록을 고쳐 달라는 따로 된 버튼은 없고, 그 기록에 이견을 남겨요(사실과 달라요)
  [
    "내 기록 고치기",
    "내가 남긴 기록의 [고치기] · 고친 이력은 남아요. 상대가 남긴 기록은 고칠 수 없고, 그 기록에 이견(사실과 달라요)을 남겨요. 이것으로 안 되는 정정 요구는 아래 '요청해야 하는 것'으로 보내 주세요",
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
  "앱에서 고칠 수 없는 내 정보의 정정 요구",
  "사진에 찍힌 다른 사람의 삭제 요청",
  "그 밖의 개인정보 문의",
] as const

// contact는 시험에서 주소 전·후 두 상태를 고정하려고 받아요. 화면은 늘 RIGHTS_CONTACT를 써요
export function RightsGuideBody({
  contact = RIGHTS_CONTACT,
}: { contact?: string | null } = {}) {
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
        {contact ? (
          <p className="m-0">
            접수: {contact} · 삭제·처리정지 요구는 받은 날부터 10일 안에 결과를
            알려요.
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

// 주요 흐름을 막지 않는 아래쪽 보조 링크. 공개 안내 주소를 새 탭으로 열어요(안내 내용은 한 벌)
export function RightsGuideLink({ className }: { className?: string }) {
  return (
    <a
      href={RIGHTS_PATH}
      // 새 탭으로 열어요: 쓰던 가입·로그인 칸, 설정 창, 링크 화면(/l#토큰)이 그대로 남아요.
      // noreferrer라 지금 주소(링크 화면이면 토큰 조각 포함 여부와 상관없이)를 넘기지 않아요
      target="_blank"
      rel="noopener noreferrer"
      className={
        className ?? "text-[13px] text-sub underline-offset-4 hover:underline"
      }
    >
      개인정보·권리 요청 안내
    </a>
  )
}

// 공개 안내 화면(/rights). 로그인 여부와 상관없이 같은 내용이고, 서버를 부르지 않아요
export function RightsPage() {
  return (
    <div className="guest-shell">
      <header>
        <Logo />
      </header>
      <main className="mt-6 space-y-4">
        <div className="space-y-1">
          <h1 className="m-0 text-xl font-bold text-ink">개인정보·권리 요청</h1>
          <p className="muted m-0 text-sm">
            내 정보와 기록에 대해 할 수 있는 일이에요.
          </p>
        </div>
        {/* 교육용 체험 안내(v0.6). 가입 전 화면의 링크로 온 사람이 휴대폰 번호를 넣기 전에 처리 안내까지 볼 수 있게 아래에 둬요 */}
        <TrialNotice />
        <section
          aria-labelledby="rights-privacy"
          className="space-y-2 text-sm [&_ul]:m-0 [&_ul]:list-disc [&_ul]:space-y-1 [&_ul]:pl-5"
        >
          <h3 id="rights-privacy" className="m-0 font-semibold text-ink">
            개인정보 처리 안내
          </h3>
          <PrivacyNoticePoints />
        </section>
        <RightsGuideBody />
        <p className="m-0 pt-2 text-sm">
          <a href="/" className="text-sub underline underline-offset-4">
            HomeStamp로 돌아가기
          </a>
        </p>
      </main>
    </div>
  )
}
