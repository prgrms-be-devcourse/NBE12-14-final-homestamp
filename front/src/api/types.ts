import type { Notice, Room } from "@/data/demo"
import type { RepairCasesApi } from "./repair-cases"
import type { RecordsApi } from "./records"
import type { AvailableActionsApi } from "./available-actions"
import type { DownloadsApi } from "./downloads"
import type { RoomPartsApi } from "./parts"
import type { PhotoUploadsApi } from "./photo-uploads"
import type { AnswersApi } from "./answers"
import type { NoticeOpened } from "./member-sms-link"
import type { SentRequestsApi } from "./sent-requests"
import type { SharingApi } from "./sharing"

// 화면이 쓰는 API 모양. HTTP(api/http-api)가 구현하고, 테스트는 요청 함수만 바꿔 끼워요.
// 명세에 응답 본문 형식이 아직 정해지지 않은 곳은 화면 모델(data/demo의 타입)을 그대로 쓰고, 백엔드 연결 때 변환 함수만 바꿉니다.
// 로그인한 계정. 호실마다 어느 측인지는 호실 연결(room.members)로 정해져요.
export interface Session {
  accountId: string
}
// 법정동 한 줄(06 4-3 GET /api/regions/search). 호실 주소는 법정동 코드와 별칭만 저장해요(decisions 2026-11-13).
// 세종특별자치시처럼 시·군·구가 없는 곳은 sigungu가 null이에요.
export interface Region {
  code: string
  sido: string
  sigungu: string | null
  dong: string
}
// 단계 선택 한 칸(06 4-3 GET /api/regions?parent=). 세 단계 모두 코드와 이름이에요.
// 시·군·구가 없는 세종은 parent=36에 이름이 null인 칸(36110) 하나가 와요. 화면은 그 칸을 저절로 고르고 단계를 건너뛰어요.
export interface RegionOption {
  code: string
  name: string | null
}
export interface HomeStampApi {
  // GET /api/rooms
  listRooms(session: Session): Promise<Room[]>
  // GET /api/me/notifications(응답 필요 먼저)
  listNotifications(session: Session): Promise<Notice[]>
  // POST /api/me/notifications/{id}/read — 읽음은 응답이 아니라 기다림 타이머는 그대로
  readNotification(session: Session, id: string): Promise<void>
  readAllNotifications(session: Session): Promise<void>
  // POST /api/me/notices/{id}/open — 회원 문자 링크(/r/)를 연다. 처음 열면 "열어 봤어요"(NOTI-3c), 남의 통지는 NOT_FOUND
  openMemberNotice(session: Session, id: string): Promise<NoticeOpened>
  // POST /api/rooms/{id}/requests/shown — 확인할 것 목록을 실제로 그린 뒤에만 불러요(미리 읽기·조회로는 부르지 않음).
  // 모은 문자 링크로 왔으면 openedNoticeId를 함께 보내 그 문자의 통지 가운데 그린 요청의 것만 열람이 돼요(#678)
  markRequestsShown(
    session: Session,
    roomId: string,
    requestIds: readonly string[],
    openedNoticeId?: string,
  ): Promise<{ viewed: number }>
  // GET /api/regions/search?q= — 동 이름으로 법정동 찾기
  searchRegions(q: string): Promise<Region[]>
  // GET /api/regions?parent= — 없으면 시·도, 2자리면 시·군·구, 5자리면 읍·면·동
  listRegions(parent?: string): Promise<RegionOption[]>
  // 수리 건(06 4장 /api/repair-cases). 도메인마다 이렇게 하나씩 더해 가요.
  repairCases: RepairCasesApi
  // 호실 부위(06 4-3 /api/rooms/{id}/parts). 수리 건·점검 기록은 이 부위의 ID(roomPartId)로 부위를 가리켜요
  parts: RoomPartsApi
  // 호실 기록 읽기와, 수리 건 API 밖의 기록 바꾸기(지불·고치기·점검·정산·호실 …)
  records: RecordsApi
  // 수리 건 밖 기록의 availableActions(호실·점검·정산·지불·고친 내용)
  actions: AvailableActionsApi
  // 호실 기록 내려받기(S-19, DL-1): 목록과 원본 사진 주소
  downloads: DownloadsApi
  // 사진 올리기(06 4-5 업로드 표, PHO-1): 고른 사진을 올리고 행동 본문에 넣을 업로드 표를 돌려줘요
  photoUploads: PhotoUploadsApi
  // 확인 카드(03 1-4, 08 12장): 내가 답할 요청 목록과 고른 답 보내기
  answers: AnswersApi
  // 보낸 쪽 통지 상태 한 줄과 다시 보내기(06 4-9, NOTI-4·6b, #536). 목업에는 두지 않아요(#711에서 목업이 빠지면 꼭 있는 칸으로 바꿔요)
  sentRequests?: SentRequestsApi
  // 다시 공유 미리보기(06 4-3 resume-sharing/preview, CONS-3h, #314). 그만두기·다시 공유 저장은 records.send로 보내요.
  // 목업에는 두지 않아요(없으면 미리보기 없이 기록 수 0으로 보내요)
  sharing?: SharingApi
}
