// 개인정보·권리 요청 공개 안내 주소(OPS-6). 운영 nginx는 없는 경로를 index.html로 보내(location /의 try_files) 직접 입력·새로 고침이 돼요
export const RIGHTS_PATH = "/rights"

// 권리 요청 접수 창구 주소. 값이 있으면 안내(/rights)와 공유 중단 결과 알림이 이 창구를 가리켜요.
// 10일은 삭제·처리정지 요구의 결과 통지에만 약속해요(03 969, 정책은 그대로). 일반 문의 전체에 10일을 걸지 않아요.
// 교육용 체험 기간(2026-12-21까지)에 한해 운영 주인 D의 메일을 써요(사용자 결정, decisions 2026-12-07 v0.6). 담당 = D.
// 대체 담당·비공개 처리 대장·수신 시험은 아직이라 정식 외부 공개 조건(권리 요청 런북 8장)을 채운 것이 아니에요
export const RIGHTS_CONTACT: string | null = "hyeseung.dev@gmail.com"

export const isRightsPath = (pathname = window.location.pathname) =>
  pathname === RIGHTS_PATH || pathname === `${RIGHTS_PATH}/`
