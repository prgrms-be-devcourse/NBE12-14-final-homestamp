// 실행 환경 설정. 실제 값은 .env의 VITE_ 변수로 바꿉니다.
// 화면은 늘 서버(HTTP)로 동작해요. 개발 화면도 bootRun을 띄우고 확인해요(#711, docs/setup.md 7장).
// - VITE_API_BASE_URL: API 주소(기본 '' = 같은 출처의 /api, 개발 서버는 vite.config의 proxy가 8080으로 넘겨요)
export const API_BASE_URL: string = import.meta.env.VITE_API_BASE_URL ?? ""
