import type { HomeStampApi, Region, RegionOption } from "./types"
import { endpoints } from "./endpoints"
import { createHttpRepairCases } from "./http-repair-cases"
import { createHttpRoomParts } from "./http-parts"
import { createHttpRecords } from "./http-records"
import { httpAvailableActions } from "./http-available-actions"
import { createHttpDownloads } from "./downloads"
import { createHttpPhotoUploads } from "./photo-uploads"
import type { HttpRequest } from "./http-client"
import { createHttpAnswers } from "./http-answers"
import { listAllRooms, roomFromSummary } from "./http-rooms"
import { toNotices } from "./http-notifications"
import type { NoticeOpened } from "./member-sms-link"
import { createHttpSentRequests } from "./sent-requests"
import { createHttpSharing } from "./sharing"

// 백엔드 연결용 구현. 응답 본문 형식이 아직 정의되지 않은 곳은 연결 때 아래 변환 함수에서 화면 모델로 맞춥니다.
const toRegions = (body: unknown) => body as Region[]
const toRegionOptions = (body: unknown) => body as RegionOption[]
export function createHttpApi(request: HttpRequest): HomeStampApi {
  const parts = createHttpRoomParts(request)
  const photoUploads = createHttpPhotoUploads(request)
  return {
    repairCases: createHttpRepairCases(request, photoUploads, parts.partsOf),
    parts,
    records: createHttpRecords(request, photoUploads),
    actions: httpAvailableActions,
    downloads: createHttpDownloads(request),
    photoUploads,
    answers: createHttpAnswers(request),
    sentRequests: createHttpSentRequests(request),
    sharing: createHttpSharing(request),
    async listRooms(s) {
      return (await listAllRooms(request)).map((b) =>
        roomFromSummary(b, s.accountId),
      )
    },
    async listNotifications() {
      return toNotices(await request<unknown>("GET", endpoints.notifications))
    },
    async searchRegions(q) {
      return toRegions(await request<unknown>("GET", endpoints.regionSearch(q)))
    },
    async listRegions(parent) {
      return toRegionOptions(
        await request<unknown>("GET", endpoints.regions(parent)),
      )
    },
    async readNotification(_s, id) {
      await request("POST", endpoints.readNotification(id), {
        idempotent: false,
      })
    },
    // 다시 불러도 같은 답이라 멱등 키를 보내지 않아요(06 4-1, 알림 읽음과 같음)
    async openMemberNotice(_s, id) {
      return request<NoticeOpened>("POST", endpoints.openNotice(id), {
        idempotent: false,
      })
    },
    // 열람은 같은 요청을 보내도 결과가 같아 멱등 키를 저장하지 않아요(06 4-1).
    async markRequestsShown(_s, roomId, requestIds, openedNoticeId) {
      return request<{ viewed: number }>(
        "POST",
        endpoints.requestsShown(roomId),
        { body: { requestIds, openedNoticeId }, idempotent: false },
      )
    },
    // 명세에 '모두 읽음' API가 없어 한 건씩 읽음 처리합니다.
    // 응답 필요 알림은 빼요: 그 알림의 읽음은 "회원이 알림을 열었다"(기다림 시작, 03 1-1)라 열어 볼 때만 보내요(#507)
    async readAllNotifications(s) {
      const list = await this.listNotifications(s)
      const results = await Promise.allSettled(
        list
          .filter((n) => !n.read && n.kind !== "RESPONSE")
          .map((n) => this.readNotification(s, n.id)),
      )
      const failed = results.find((r) => r.status === "rejected")
      if (failed) throw failed.reason
    },
  }
}
