// 개인정보·권리 요청 공개 안내 주소(OPS-6). 운영 nginx는 없는 경로를 index.html로 보내(location /의 try_files) 직접 입력·새로 고침이 돼요
export const RIGHTS_PATH = "/rights"

export const isRightsPath = (pathname = window.location.pathname) =>
  pathname === RIGHTS_PATH || pathname === `${RIGHTS_PATH}/`
