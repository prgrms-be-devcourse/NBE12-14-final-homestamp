// 개인정보·권리 요청 공개 안내 주소(OPS-6). 운영 nginx는 없는 경로를 index.html로 보내(location /의 try_files) 직접 입력·새로 고침이 돼요
export const RIGHTS_PATH = "/rights"

// 권리 요청 접수 창구 주소. 사용자가 정한 뒤 넣어요. 정하기 전에는 안내(/rights)와 공유 중단 결과 알림이 창구·기한을
// 약속하지 않아요. 10일은 삭제·처리정지 요구의 결과 통지에만 약속해요(03 969, 정책은 그대로). 일반 문의 전체에 10일을 걸지 않아요
export const RIGHTS_CONTACT: string | null = null

export const isRightsPath = (pathname = window.location.pathname) =>
  pathname === RIGHTS_PATH || pathname === `${RIGHTS_PATH}/`
