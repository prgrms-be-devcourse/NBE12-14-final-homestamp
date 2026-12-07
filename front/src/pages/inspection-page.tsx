import { sharingStopLimits } from "@/lib/workflows"
import { isAlone } from "@/lib/repair-rules"
import { STOP_SHARING_TEXT } from "@/api/sharing"
import {
  inspectionIdIn,
  notInSpec,
  post,
  postWithPhotos,
  type RecordRequest,
} from "@/api/records"
import { endpoints } from "@/api/endpoints"
import { useState, type ReactNode } from "react"
import { Camera, Lock, Plus, User } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Card, CardContent } from "@/components/ui/card"
import { Input } from "@/components/ui/input"
import { Panel } from "@/components/common/blocks"
import {
  EmptyState,
  ErrorState,
  LoadingState,
} from "@/components/common/states"
import { Notice } from "@/components/common/notice"
import { ActionDialog } from "@/components/common/action-dialog"
import { autocloseDueOf, autocloseText, moveOutEndsNow } from "@/lib/room-end"
import { PhotoGallery } from "@/features/photo/photo-gallery"
import { RecordDescription } from "@/components/common/record-description"
import { RepairListItem, StatusTag } from "@/components/common/home-dashboard"
import { RoomFinancials } from "@/features/settlement/room-financials"
import { RepairCandidates } from "@/features/settlement/repair-candidates"
import {
  ConfirmAllItems,
  InspectionItemCorrections,
  MissingDefectDialog,
} from "@/features/inspection/inspection-corrections"
import { InspectionDisputes } from "@/features/inspection/inspection-disputes"
import { InspectionSentLine } from "@/features/inspection/inspection-sent-line"
import { SupplementNotes } from "@/components/common/supplement-notes"
import { ComparisonRow } from "@/features/inspection/comparison-row"
import { WrongPhotos } from "@/features/repair/repair-records"
import { splitWrong } from "@/features/repair/record-photos"
import type {
  DemoState,
  Inspection,
  PartPhoto,
  RecordTarget,
  Repair,
  Role,
  Room,
  Settlement,
} from "@/data/demo"
import { other } from "@/data/demo"
import {
  confirmItem,
  respondItem,
  supplementItem,
  addedItemAnswerText,
  inspectionSteps,
  lockAloneDialogText,
  lockAloneText,
  requestConfirmText,
  addsMissingDefect,
  confirmNoDefects,
  confirmAllButtons,
  confirmReach,
  counterpartItemsAwaitingAnswer,
  finishSoloInspection,
  inspectionStatus,
  kindLabel,
  lockedAlone,
  lockedAloneAwaiting,
  lockedWithNoDefects,
  lockInspectionAlone,
  sessionOf,
  startInspection,
} from "@/lib/inspection-rules"
import type { maskOf } from "@/lib/photo-privacy"
import { ackText, sideName, sideText } from "@/lib/words"
import { reaskWaitDays } from "@/lib/reask"
import { hasAction, type InspectionAction } from "@/api/actions"
import { useApi } from "@/api/hooks"
import { RespondButtons } from "@/components/common/respond-buttons"
import {
  ReaskWait,
  SupplementRequest,
} from "@/components/common/supplement-request"
import { groupByMark, sideBySideRows } from "@/lib/side-by-side-photos"

type Commit = (
  request: RecordRequest,
  text: string,
  update: (d: DemoState) => void,
  eventRoomId?: string,
  privateTo?: Role,
  recordTarget?: RecordTarget,
) => void | Promise<boolean> // lib/record-commands의 Commit과 같아요. 저장을 기다릴 때 성공 여부를 받아요

export interface InspectionPageProps {
  page: "inspection" | "checkout"
  room: Room
  roomId: string
  role: Role
  db: DemoState
  readOnly: boolean
  session: ReturnType<typeof sessionOf>
  moveIn: ReturnType<typeof inspectionStatus>
  sessKind: "in" | "out"
  moveInMine: boolean
  inspectionLocked: boolean
  needMoveInDate: boolean
  partPhotos: PartPhoto[]
  visibleInspections: Inspection[]
  inspectionItems: Inspection[]
  repairs: Repair[]
  settlements: Settlement[]
  commit: Commit
  toast: (text: string) => void
  open: (m: "repair" | "inspection" | "settlement") => void
  setKind: (k: "in" | "out") => void
  detail: (id: string) => void
  requestMoveInCheck: () => Promise<boolean> | void
  inspectionAct: (
    request: RecordRequest,
    text: string,
    update: (d: DemoState) => void,
    targetId: string,
  ) => Promise<boolean> | void
  itemMasks: (i: Inspection, wrong?: boolean) => ReturnType<typeof maskOf>[]
  photoContent: (p: PartPhoto) => ReactNode
  // 입주 점검 항목에서 같은 부위·제목으로 하자 등록 창을 열어요(입주 때 있던 하자를 고칠 때)
  onRepairFrom?: (i: Inspection) => void
  settlementLoadFailed?: boolean
  onRetrySettlement?: () => void
}

// S-14 점검(입주·퇴거, 나란히 보기). 퇴거 화면에는 거주 종료와 정산(S-15)이 함께 있어요.
export function InspectionPage({
  page,
  room,
  roomId,
  role,
  db,
  readOnly,
  session,
  moveIn,
  sessKind,
  moveInMine,
  inspectionLocked,
  needMoveInDate,
  partPhotos,
  visibleInspections,
  inspectionItems,
  repairs,
  settlements,
  commit,
  toast,
  open,
  setKind,
  detail,
  requestMoveInCheck,
  inspectionAct,
  itemMasks,
  photoContent,
  onRepairFrom,
  settlementLoadFailed,
  onRetrySettlement,
}: InspectionPageProps) {
  const [missingOpen, setMissingOpen] = useState(false)
  const [finishing, setFinishing] = useState(false)
  const [confirmAction, setConfirmAction] = useState<
    "request" | "finish-alone" | "lock-alone" | "no-defects" | null
  >(null)
  // 버튼은 서버가 준 availableActions로만 그려요(08 0장 원칙 6). 값은 api.actions가 줘요(GET /api/inspections/{id}).
  const { actions: available } = useApi()
  const actions = available.inspection(db, room, sessKind, role, {
    readOnly,
  })
  const has = (a: InspectionAction) => hasAction(actions, a)
  // 잠기기 전 [+] 버튼이 '빠뜨린 하자 더하기' 창을 여는지(아니면 기록 창). 잠긴 뒤는 늘 그 창이에요
  const addsMissing = addsMissingDefect(moveIn, moveInMine)
  // 더한 하자·확인 요청에 답할 상대가 있는지(서버와 같은 기준). HTTP 안내 문구가 오지 않을 답을 기다리게 하지 않게 써요
  const reach = confirmReach(room)
  // 입주 점검 시작 때 입주일을 물을지: 호실 입주일이 비어 있을 때만(INSP-2b). 목업은 이때만 시작 버튼을 줘요
  // 퇴거 점검은 입주일을 묻지 않아요(06 4-7, moveInDate를 보내면 VALIDATION_FAILED)
  const startingMoveOut = sessKind === "out"
  const askMoveInDate = !startingMoveOut && !room.since
  // 혼자 기록(상대 없이 잠갔거나 아직 상대가 없음): 머리말에 한 번만 알리고 항목마다 붙이지 않아요
  const soloView = lockedAlone(session) || isAlone(room)
  const itemActions = (i: Inspection) =>
    available.inspectionItem(i, role, { readOnly })
  // 점검 하자 항목: 썸네일 + 지금 기록(제목·부위·설명·상태)만. 이견·사진 추가·고친 이력은 항목의 '경과'에서 펼쳐 봐요.
  // 입주 점검 항목 카드 겉모양(흰 카드 · 안쪽 여백). 안쪽 배치는 rec-item 규칙 그대로
  const inspectionCard =
    "min-w-0 self-start rounded-2xl border border-line bg-white [&>.rec-item]:p-4"
  const inspectionContent = (i: Inspection, inComparison = false) => (
    <div className="rec-item relative">
      <div className="rec-thumb">
        <PhotoGallery
          title={i.title}
          description={i.description}
          photos={splitWrong(i.photos, i.wrongPhotos).main}
          masks={itemMasks(i, false)}
          redacted={
            splitWrong(
              i.photos.map((_, index) => i.serverPhotos?.[index]?.redacted),
              i.wrongPhotos,
            ).main
          }
          art={i.art}
          layout="compact"
        />
      </div>
      <div className="rec-body">
        <div className="rec-head pr-10">
          <h3>{i.title}</h3>
          {/* 작성 중·혼자 기록은 점검 머리말에 한 번만 보여요. 항목에는 상대가 답한 것(확인·보충·이견)과 확인 기다림만(테스트 피드백 14) */}
          {i.publication !== "draft" &&
            !i.solo &&
            !(
              soloView &&
              (lockedAloneAwaiting(session, i) || i.ack === "확인 대기")
            ) && (
              <StatusTag>
                {lockedAloneAwaiting(session, i)
                  ? `${sideName(other(i.author))} 확인 없음`
                  : ackText(i.ack)}
              </StatusTag>
            )}
        </div>
        <small className="rec-meta">
          {!inComparison && (
            <>
              {i.zone} · {i.kind === "in" ? "입주 기존 하자" : "퇴거 점검 하자"}{" "}
              ·{" "}
            </>
          )}
          {sideName(i.author)} 등록{i.late ? " · 입주 후 등록" : ""}
          {i.afterEnd ? " · 거주 종료 뒤 추가" : ""}
        </small>
        <RecordDescription text={i.description} />
        {/* 입주 때 있던 하자도 고치려면 같은 부위로 새 수리 건을 남겨요. 점검 항목은 그날 기록으로 그대로예요 */}
        {onRepairFrom &&
          i.kind === "in" &&
          i.publication !== "draft" &&
          room.status === "거주 중" &&
          !readOnly && (
            <Button
              variant="outline"
              size="sm"
              className="self-start"
              onClick={() => onRepairFrom(i)}
            >
              이 하자 수리 등록
            </Button>
          )}
        <WrongPhotos
          photos={splitWrong(i.photos, i.wrongPhotos).wrong}
          masks={itemMasks(i, true)}
        />
        {hasAction(itemActions(i), "respond") && (
          <RespondButtons
            size="sm"
            answered={
              i.ack === "보충 요청"
                ? "NEED_MORE"
                : i.ack === "이견"
                  ? "DISPUTE"
                  : undefined
            }
            onRespond={async (answer, reason) => {
              const ok = await (answer === "ACK"
                ? inspectionAct(
                    post(endpoints.inspectionItemAction(i.id, "respond"), {
                      answer: "ACK",
                      seenVersionNo: i.version ?? 1,
                    }),
                    `${i.title} · 점검 확인 · 본 모습 ${i.version ?? 1}번`,
                    (d) => confirmItem(d, role, i.id, i.version ?? 1),
                    i.id,
                  )
                : inspectionAct(
                    post(endpoints.inspectionItemAction(i.id, "respond"), {
                      answer,
                      reason,
                      seenVersionNo: i.version ?? 1,
                    }),
                    `${i.title} · 점검 ${answer === "NEED_MORE" ? "보충 요청" : "이견"} · ${reason}`,
                    (d) =>
                      respondItem(
                        d,
                        role,
                        i.id,
                        answer === "NEED_MORE" ? "보류" : "이견",
                        reason,
                      ),
                    i.id,
                  ))
              if (ok === false)
                return "응답을 보내지 못했어요. 다시 시도해 주세요."
            }}
          />
        )}
        {hasAction(itemActions(i), "supplement") ? (
          <SupplementRequest
            size="sm"
            waitDays={reaskWaitDays(i.reaskedAt)}
            onSupplement={async (data) => {
              const ok = await inspectionAct(
                postWithPhotos(
                  endpoints.inspectionItemAction(i.id, "supplement"),
                  { description: data.text || null },
                  data.photos,
                ),
                `${i.title} · 보충하고 다시 확인 요청`,
                (d) => supplementItem(d, role, i.id, data),
                i.id,
              )
              if (ok === false)
                return "보충을 보내지 못했어요. 다시 시도해 주세요."
            }}
          />
        ) : (
          // 내 항목이 보류·이견을 받았는데 7일이 안 지나 서버가 보충을 주지 않으면 언제부터 되는지 보여요
          i.author === role &&
          (i.ack === "보충 요청" || i.ack === "이견") &&
          !readOnly && <ReaskWait reaskedAt={i.reaskedAt} />
        )}
        <InspectionItemCorrections
          i={i}
          db={db}
          role={role}
          readOnly={readOnly}
          actions={itemActions(i)}
          correctionActionsOf={(c, list) =>
            available.correction(c, role, list, { readOnly })
          }
          onAct={inspectionAct}
          history={
            i.disputes?.length || i.supplements?.length ? (
              <>
                <InspectionDisputes disputes={i.disputes} />
                {/* 보류·이견 뒤 쓴 쪽이 덧붙인 설명(#728) */}
                <SupplementNotes notes={i.supplements} by={i.author} />
              </>
            ) : undefined
          }
        />
      </div>
    </div>
  )
  return (
    <>
      {(() => {
        /* 점검 머리(입주·퇴거 같은 모양): 기준·상태 한 줄 + 4칸 진행 막대(화면 기본 틀 9장 '입주 점검 · 기준 · 잠김'). 퇴거는 단계 계산을 그대로 두고 거주 기간 상태·점검 시작일을 더 보여 줘요 */ const out =
          page === "checkout"
        const cur = out
          ? room.status === "정산 완료"
            ? 4
            : room.status === "거주 종료"
              ? 2
              : session
                ? 1
                : 0
          : moveIn === "잠김"
            ? 4
            : moveIn === "확인 요청"
              ? 2
              : 0
        // 아직 시작하지 않았으면(점검 없음) 첫 칸도 채우지 않아요. 지금 단계 표시는 그대로예요(UX-17)
        const started = out ? cur > 0 || Boolean(session) : moveIn !== "없음"
        // 정산 자동 마감 예정일(서버 값, 거주 종료일 때만)
        const autocloseDue = out ? autocloseDueOf(room) : undefined
        const steps = out
          ? ["퇴거 점검", "거주 종료", "정산 항목 · 보증금 확인", "정산 완료"]
          : inspectionSteps(reach)
        return (
          <Card className="mb-5 min-w-0 gap-3 rounded-[18px] border border-line bg-white py-4 shadow-[0_1px_2px_#1f2a330a] ring-0">
            <CardContent className="space-y-3 px-5 max-md:px-4">
              <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
                <strong className="text-[17px] font-bold text-ink">
                  {out ? "퇴거 점검" : "입주 점검"}
                </strong>
                {out && <StatusTag>{room.status}</StatusTag>}
                {/* 지금 어디까지 왔나 한 꼬리표만. 누가 썼는지·잠김 같은 말은 빼고, 끝나면 자물쇠로 보여요(테스트 피드백 14) */}
                {moveIn === "잠김" && (
                  <Lock size={14} className="text-sub" aria-label="잠김" />
                )}
                <StatusTag>
                  {moveIn === "잠김"
                    ? lockedWithNoDefects(session)
                      ? "끝남 · 하자 없음"
                      : "끝남"
                    : moveIn === "없음"
                      ? "시작 전"
                      : moveIn === "확인 요청"
                        ? moveInMine && reach === "none"
                          ? "확인 요청함"
                          : "확인 기다리는 중"
                        : "작성 중"}
                </StatusTag>
                {lockedAlone(session) && moveIn !== "없음" && (
                  <span className="inline-flex h-6 items-center gap-1 rounded-full border border-dashed border-line-strong bg-white px-2 text-xs font-bold text-sub">
                    <User size={12} aria-hidden />
                    혼자 마친 점검
                  </span>
                )}
                {room.since && (
                  <span className="text-[13px] text-sub">
                    입주일 {room.since}
                  </span>
                )}
                {out && session?.startedAt && (
                  <span className="text-[13px] text-sub">
                    · 퇴거 점검 시작 {session.startedAt}
                  </span>
                )}
                {!out && session?.lateOn && (
                  <StatusTag>{`입주 후 등록(${session.lateOn})`}</StatusTag>
                )}
              </div>
              {out && autocloseDue && (
                <p className="m-0 text-[13px] leading-[1.6] text-sub">
                  {autocloseText(autocloseDue)}
                </p>
              )}
              {!out && session?.lateOn && (
                <p className="m-0 text-[13px] leading-[1.6] text-sub">
                  입주 후에 등록된 기록이에요. 입주 당시 상태와 다를 수 있어요.
                </p>
              )}
              <ol
                className="m-0 flex list-none gap-1.5 p-0"
                aria-label={
                  out ? "퇴거 · 정산 진행 단계" : "입주 점검 진행 단계"
                }
              >
                {steps.map((x, n) => (
                  <li
                    key={x}
                    aria-current={n === cur ? "step" : undefined}
                    className="flex min-w-0 flex-1 flex-col gap-1"
                  >
                    <span
                      className={
                        // 퇴거 점검 없이 정산부터 열었으면 첫 칸(퇴거 점검)은 비워 둬요(UX-17)
                        (n < cur || (n === cur && started)) &&
                        !(out && n === 0 && !session)
                          ? "h-1.5 rounded-full bg-brand"
                          : "h-1.5 rounded-full bg-chip"
                      }
                      aria-hidden
                    />
                    <span
                      className={
                        n === cur
                          ? "text-xs leading-tight font-bold break-keep text-brand"
                          : n < cur
                            ? "text-xs leading-tight break-keep text-ink"
                            : "text-xs leading-tight break-keep text-sub"
                      }
                    >
                      {x}
                    </span>
                  </li>
                ))}
              </ol>
            </CardContent>
          </Card>
        )
      })()}
      {/* 입주 점검 시작(화면 기본 틀 9-1, INSP-2b): 입주일이 비어 있으면 입주일을 받아 저장과 시작을 한 번에. 받기 전에는 점검을 시작하지 않아요.
          서버 연결 때는 호실 상세의 inspections(입주 점검 시작)가 있을 때 보여요.
          퇴거 화면이면 퇴거 점검 시작(move-out-inspections, 06 4-3, #660): 입주일을 묻지 않고 거주 종료 뒤에도 시작해요 */}
      {has("start") && (
        <Card className="mb-5 min-w-0 gap-3 rounded-[18px] border border-turn-line bg-turn-soft py-4 shadow-none ring-0">
          <CardContent className="px-5 max-md:px-4">
            <form
              className="flex flex-col gap-2"
              onSubmit={(e) => {
                e.preventDefault()
                const date = String(
                  new FormData(e.currentTarget).get("moveInDate") || "",
                )
                if (askMoveInDate && !date) {
                  toast("입주일을 골라 주세요.")
                  return
                }
                // 06 4-7: 호실 입주일이 비어 있을 때만 moveInDate를 보내요(이미 있으면 VALIDATION_FAILED)
                commit(
                  post(endpoints.inspections(roomId), {
                    kind: startingMoveOut ? "MOVE_OUT" : "MOVE_IN",
                    ...(askMoveInDate ? { moveInDate: date } : {}),
                  }),
                  startingMoveOut
                    ? "퇴거 점검 시작"
                    : askMoveInDate
                      ? `입주일 ${date} · 입주 점검 시작`
                      : "입주 점검 시작",
                  (d) =>
                    startInspection(
                      d,
                      roomId,
                      sessKind,
                      role,
                      askMoveInDate ? date : undefined,
                    ),
                )
              }}
            >
              <strong className="text-[17px] font-bold text-ink">
                {startingMoveOut ? "퇴거 점검 시작" : "입주 점검 시작"}
              </strong>
              {askMoveInDate && (
                <label htmlFor="move-in-date" className="text-[15px] text-ink">
                  이 집에 들어온 날을 알려 주세요
                </label>
              )}
              <div className="flex gap-2 max-sm:flex-col">
                {askMoveInDate && (
                  <Input
                    id="move-in-date"
                    name="moveInDate"
                    type="date"
                    required
                    className="h-10 bg-white text-base sm:max-w-56"
                  />
                )}
                <Button type="submit">
                  {startingMoveOut ? "퇴거 점검 시작" : "입주 점검 시작"}
                </Button>
              </div>
              <small className="text-[13px] text-sub">
                {startingMoveOut
                  ? "먼저 시작한 쪽이 기준 기록을 쓰고, 시작하면 정산이 열려요."
                  : askMoveInDate
                    ? "계약서의 입주일을 입력해 주세요. 입주일 이후 시작하면 ‘입주 후 등록’이 붙어요."
                    : "먼저 시작한 쪽이 기준 기록을 써요. 입주일 이후 시작하면 ‘입주 후 등록’이 붙어요."}
              </small>
            </form>
          </CardContent>
        </Card>
      )}
      <Panel
        title={
          page === "inspection"
            ? "입주 당시 상태 기록"
            : "퇴거 점검 · 같은 부위 비교"
        }
        action={
          inspectionLocked || addsMissing
            ? has("items") && (
                <Button variant="outline" onClick={() => setMissingOpen(true)}>
                  <Plus />
                  빠뜨린 하자 더하기
                </Button>
              )
            : // 기록 창은 하자 항목(items)과 부위 사진(part-photos)을 함께 받아요. 서버가 둘 중 하나라도 주면 열어요
              (has("items") || has("part-photos")) && (
                <Button
                  variant="outline"
                  onClick={() => {
                    setKind(page === "inspection" ? "in" : "out")
                    open("inspection")
                  }}
                >
                  <Plus />
                  {page === "inspection"
                    ? "입주 당시 기록 남기기"
                    : "점검 기록 추가"}
                </Button>
              )
        }
      >
        {/* 상태 글은 위 점검 머리에 있어요. 여기에는 행동 버튼 줄과 핵심 안내를 분리해 배치해요 */}
        <div className="mb-5 space-y-2.5 empty:hidden">
          <div className="flex flex-wrap items-center gap-2 empty:hidden">
            {has("request-confirm") && (
              <Button type="button" onClick={() => setConfirmAction("request")}>
                점검 확인 요청
              </Button>
            )}
            {has("finish-alone") && (
              <Button
                type="button"
                variant="outline"
                onClick={() => setConfirmAction("finish-alone")}
              >
                혼자 점검 완료
              </Button>
            )}
            {/* 상대 사정으로 혼자 진행할 수 있을 때만 서버가 줘요(06 4-7 lock-alone) */}
            {has("lock-alone") && (
              <Button
                type="button"
                variant="outline"
                onClick={() => setConfirmAction("lock-alone")}
              >
                혼자 점검 잠그기
              </Button>
            )}
            {confirmAllButtons(session, moveInMine, has("confirm-all"))
              .noDefects && (
              <Button
                type="button"
                onClick={() => setConfirmAction("no-defects")}
              >
                하자 기록 없음 확인
              </Button>
            )}
            {!readOnly &&
              confirmAllButtons(session, moveInMine, has("confirm-all"))
                .items && (
                <ConfirmAllItems
                  room={room}
                  items={inspectionItems}
                  db={db}
                  role={role}
                  onAct={inspectionAct}
                />
              )}
            {/* 퇴거 점검 마침(06 S-14, INSP-3): 세입자는 바로 거주 종료, 집주인은 세입자에게 거주 종료 요청.
                점검 전체 행동 버튼(확인 요청·혼자 완료·모두 확인·퇴거 완료)을 패널 상단 한 자리에 고정해요. */}
            {page === "checkout" && has("finish") && (
              // 서버는 finish를 거주 중에만 줘요(호실의 move-out과 같은 판단, 06 4-7). 거주 종료 뒤에는 이 버튼이 아예 없어요.
              // 되돌릴 수 없는 거주 종료로 이어지는 큰 전환이라 늘 보조(외곽선)로 둬요. 뜻·전이·확인 창은 그대로예요
              <Button
                type="button"
                variant="outline"
                onClick={() => setFinishing(true)}
              >
                퇴거 점검 완료
              </Button>
            )}
          </div>
          {page === "checkout" && has("finish") && (
            // 누르기 전에 결과를 알려요. 확인 창 문구와 같은 판단(moveOutEndsNow)이에요
            <p className="muted m-0 text-sm">
              [퇴거 점검 완료]를 누르면{" "}
              {moveOutEndsNow(room, role)
                ? "거주가 끝나고 되돌릴 수 없어요."
                : "세입자에게 거주 종료 확인을 요청해요."}
            </p>
          )}
          <div className="space-y-1.5 empty:hidden [&>small]:block [&>small]:rounded-[12px] [&>small]:bg-soft [&>small]:px-3.5 [&>small]:py-2.5">
            {/* 내가 보낸 점검 확인 요청의 통지 상태 한 줄과 [다시 보내기](06 NOTI-4a·6b, #736). 기다림·미확인일 때만 보여요 */}
            <InspectionSentLine session={session} />
            {has("lock-alone") && (
              <small className="muted">{lockAloneText(reach)}</small>
            )}
            {session?.soloLocked && (
              <small className="muted">
                상대가 연결되면 확인 요청이 한 번에 가요.
              </small>
            )}
            {moveIn === "작성 중" && !moveInMine && (
              <small className="muted">
                {sideText(session!.author)}이 기준 기록을 쓰고 있어요.
                {addsMissing && has("items")
                  ? ` 그사이 빠진 하자를 더할 수 있어요. ${addedItemAnswerText(reach)}`
                  : ""}
              </small>
            )}
            {((moveIn === "없음" && !needMoveInDate) ||
              (moveIn === "작성 중" && moveInMine)) && (
              <small className="muted">
                {reach === "none"
                  ? "지금은 확인할 상대가 없어 요청이 상대에게 가지 않아요. ‘점검 확인 요청’을 누른 뒤 혼자 잠글 수 있어요."
                  : "‘점검 확인 요청’을 눌러야 상대에게 보여요."}
              </small>
            )}
            {moveIn === "확인 요청" && session?.noDefects && (
              <small className="muted">
                {counterpartItemsAwaitingAnswer(session, inspectionItems)
                  ? moveInMine
                    ? "하자 기록 없음으로 확인을 요청했어요."
                    : has("confirm-all")
                      ? "상대가 하자 기록 없음으로 확인을 요청했어요."
                      : "내가 더한 항목에 상대가 답하면 점검이 잠겨요."
                  : moveInMine
                    ? reach === "none"
                      ? addedItemAnswerText(reach)
                      : "상대가 확인하면 점검이 잠겨요."
                    : "상대가 하자 기록 없음으로 확인을 요청했어요."}
              </small>
            )}
            {moveIn === "확인 요청" && !session?.noDefects && (
              <small className="muted">
                {moveInMine
                  ? reach === "none"
                    ? addedItemAnswerText(reach)
                    : "상대가 모든 항목에 답하면 점검이 잠겨요."
                  : has("confirm-all") ||
                      inspectionItems.some(
                        (item) =>
                          available.inspectionItem(item, role, { readOnly })
                            .length > 0,
                      )
                    ? "항목마다 답하거나 ‘남은 항목 모두 확인’을 눌러 주세요."
                    : null}
              </small>
            )}
          </div>
        </div>
        {page === "checkout" && sharingStopLimits(room) && (
          // 공유를 그만둔 사람이 계속할 수 있는 것(03 B "나는 계속", F-16). 상대 점검에 답하기·돈 기록은 다시 공유한 뒤예요
          <p className="muted mb-4 text-sm" role="note">
            공유를 그만둔 상태예요. {STOP_SHARING_TEXT.continues}
          </p>
        )}
        {page === "checkout" && (
          <p className="muted mb-4 text-sm">
            적지 않은 부위는 ‘기록 없음’으로 남아요.
          </p>
        )}
        {page === "inspection" ? (
          <div className="grid grid-cols-[repeat(auto-fill,minmax(min(100%,340px),1fr))] items-start gap-4">
            {partPhotos
              .filter((p) => p.kind === "in")
              .map((p) => (
                <div className={inspectionCard} key={p.id}>
                  {photoContent(p)}
                </div>
              ))}
            {visibleInspections
              .filter((i) => i.roomId === roomId && i.kind === "in")
              .map((i) => (
                <div className={inspectionCard} key={i.id}>
                  {inspectionContent(i)}
                </div>
              ))}
            {/* 적지 않은 부위는 '기록 없음'(문서 9장 [반드시]) — 목록 끝 얇은 한 줄 */}
            <div className="col-span-full flex flex-wrap items-center gap-x-2 gap-y-0.5 rounded-[12px] border border-dashed border-line px-4 py-3 text-sm text-sub">
              <Camera size={16} aria-hidden />
              <strong className="font-semibold">그 밖의 부위</strong>
              <span>입주 점검에 기록 없음</span>
            </div>
          </div>
        ) : (
          <div className="flex flex-col gap-2">
            {/* 기록이 있는 부위마다 입주 · 수리 · 퇴거를 한 줄로(기획서 283·473, S-14). 적지 않은 칸은 '기록 없음'(상태와 규칙 H) */}
            {(() => {
              // 서버 연결 때는 퇴거 점검 상세의 sideBySide(06 4-7, INSP-3b)가 부위 묶음·순서·표시를 정해요.
              // 기록은 받아 둔 입주·퇴거 항목과 수리 건에서 ID로 찾아요(같은 보이는 범위). 표시가 없는 칸에는 표시를 붙이지 않아요
              const serverParts = session?.server?.sideBySide
              if (serverParts) {
                // 부위 사진은 점검 상세의 partPhotos를 부위 ID로 맞춰요(F-11)
                const serverRows = sideBySideRows(
                  serverParts,
                  partPhotos,
                  roomId,
                )
                if (!serverRows.length)
                  return (
                    <EmptyState
                      title="아직 나란히 볼 기록이 없어요"
                      description="입주 점검·수리·퇴거 점검에 기록한 부위가 여기에 한 줄씩 나란히 보여요."
                    />
                  )
                const items = (ids: string[]) =>
                  ids.flatMap((id) => {
                    const i = visibleInspections.find((x) => x.id === id)
                    return i
                      ? [<div key={i.id}>{inspectionContent(i, true)}</div>]
                      : []
                  })
                // 서버 표시(mark)로만 묶어요(lib groupByMark). 표시가 없으면 제목 없이 한 목록이에요
                const groups = groupByMark(serverRows)
                return groups.flatMap((g) => [
                  ...(g.title
                    ? [
                        <h3
                          key={`group-${g.key}`}
                          className="mt-2 mb-0 flex items-baseline gap-2 text-[15px] font-bold text-ink first:mt-0"
                        >
                          {g.title}
                          <span className="text-sm font-medium text-sub">
                            {g.rows.length}곳
                          </span>
                        </h3>,
                      ]
                    : []),
                  ...g.rows.map((p) => (
                    <ComparisonRow
                      key={p.roomPartId}
                      zone={p.partName}
                      columns={[
                        {
                          key: "in",
                          label: "입주",
                          hint:
                            p.mark === "PREEXISTING"
                              ? "입주 기존 하자"
                              : undefined,
                          items: [
                            ...p.moveInPhotos.map((x) => (
                              <div key={x.id}>{photoContent(x)}</div>
                            )),
                            ...items(p.moveInItemIds),
                          ],
                          empty: "입주 점검에 기록 없음",
                        },
                        {
                          key: "repair",
                          label: "수리",
                          hint:
                            p.mark === "DURING_STAY"
                              ? "거주 중 하자"
                              : undefined,
                          items: p.repairCaseIds.flatMap((id) => {
                            const x = repairs.find((r) => r.id === id)
                            return x
                              ? [
                                  <RepairListItem
                                    key={x.id}
                                    r={x}
                                    role={role}
                                    onOpen={() => detail(x.id)}
                                  />,
                                ]
                              : []
                          }),
                          empty: "수리 기록 없음",
                        },
                        {
                          key: "out",
                          label: "퇴거",
                          items: [
                            ...p.moveOutPhotos.map((x) => (
                              <div key={x.id}>{photoContent(x)}</div>
                            )),
                            ...items(p.moveOutItemIds),
                          ],
                          empty: "퇴거 점검에 기록 없음",
                        },
                      ]}
                    />
                  )),
                ])
              }
              const zones = Array.from(
                new Set([
                  ...visibleInspections
                    .filter((i) => i.roomId === roomId)
                    .map((i) => i.zone),
                  ...partPhotos.map((p) => p.zone),
                  ...repairs.map((x) => x.zone),
                ]),
              )
              if (!zones.length)
                return (
                  <EmptyState
                    title="아직 나란히 볼 기록이 없어요"
                    description="입주 점검·수리·퇴거 점검에 기록한 부위가 여기에 한 줄씩 나란히 보여요."
                  />
                )
              const records = (k: "in" | "out", z: string) => [
                ...partPhotos
                  .filter((p) => p.kind === k && p.zone === z)
                  .map((p) => <div key={p.id}>{photoContent(p)}</div>),
                ...visibleInspections
                  .filter(
                    (i) => i.roomId === roomId && i.kind === k && i.zone === z,
                  )
                  .map((i) => (
                    <div key={i.id}>{inspectionContent(i, true)}</div>
                  )),
              ]
              return zones.map((z) => (
                <ComparisonRow
                  key={z}
                  zone={z}
                  columns={[
                    {
                      key: "in",
                      label: "입주",
                      hint: "입주 기존 하자",
                      items: records("in", z),
                      empty: "입주 점검에 기록 없음",
                    },
                    {
                      key: "repair",
                      label: "수리",
                      hint: "거주 중 하자",
                      items: repairs
                        .filter((x) => x.zone === z)
                        .map((x) => (
                          <RepairListItem
                            key={x.id}
                            r={x}
                            role={role}
                            alone={isAlone(room)}
                            onOpen={() => detail(x.id)}
                          />
                        )),
                      empty: "수리 기록 없음",
                    },
                    {
                      key: "out",
                      label: "퇴거",
                      items: records("out", z),
                      empty: "퇴거 점검에 기록 없음",
                    },
                  ]}
                />
              ))
            })()}
          </div>
        )}

        <MissingDefectDialog
          open={missingOpen}
          kind={page === "inspection" ? "in" : "out"}
          onRepair={
            page === "inspection" && room.status === "거주 중"
              ? () => open("repair")
              : undefined
          }
          room={room}
          role={role}
          onClose={() => setMissingOpen(false)}
          onAct={inspectionAct}
        />

        <ActionDialog
          open={finishing}
          title="퇴거 점검 완료"
          description={
            moveOutEndsNow(room, role)
              ? "거주 종료가 되고 되돌릴 수 없어요. 이제 정산을 마무리해요."
              : "세입자에게 거주 종료 확인을 요청해요."
          }
          submitLabel="퇴거 점검 완료"
          onClose={() => setFinishing(false)}
          onSubmit={async () => {
            const direct = moveOutEndsNow(room, role)
            // 저장을 기다려요(ActionDialog가 그동안 버튼을 막아요). 실패면 창을 그대로 두고 문구를 보여 줘요
            const saved: boolean | void = await commit(
              post(
                endpoints.inspectionAction(
                  inspectionIdIn(room, "out"),
                  "finish",
                ),
              ),
              direct
                ? "퇴거 점검 마침 · 거주 종료"
                : "퇴거 점검 마침 · 거주 종료 요청",
              (d) => {
                const r = d.rooms.find((r) => r.id === roomId)!
                if (direct) r.status = "거주 종료"
                else r.endRequested = true
              },
            )
            if (saved === false)
              return "점검을 마치지 못했어요. 다시 시도해 주세요."
          }}
        >
          <p className="muted">
            점검은 따로 잠겨요. 잠기기 전까지 상대가 항목을 확인하고 빠진 하자를
            더할 수 있어요.
          </p>
        </ActionDialog>
      </Panel>
      {page === "checkout" && room.endUnconfirmed && (
        <Notice className="mb-5">
          거주 종료 · 세입자 답이 없어 집주인이 혼자 남겼어요.
        </Notice>
      )}
      {/* 정산은 서버에서 받은 것만 보여요(06 4-8, #442). 아직 열지 않았으면(404) [정산 열기] */}
      {page === "checkout" && !room.settlement && (
        <Panel title="정산" className="my-[22px]">
          {room.settlement === null ? (
            <>
              <p className="muted">아직 정산을 열지 않았어요.</p>
              {!readOnly && (
                <div className="actions mt-4">
                  <Button
                    onClick={() =>
                      commit(
                        post(endpoints.openSettlement(roomId)),
                        "정산 열기",
                        () => {},
                      )
                    }
                  >
                    정산 열기
                  </Button>
                </div>
              )}
            </>
          ) : settlementLoadFailed ? (
            <ErrorState
              message="정산을 불러오지 못했어요."
              onRetry={onRetrySettlement}
            />
          ) : (
            <LoadingState label="정산을 불러오는 중이에요" />
          )}
        </Panel>
      )}
      {page === "checkout" && room.settlement && (
        <RoomFinancials
          server={room.settlement ?? undefined}
          room={room}
          role={role}
          items={settlements}
          onAction={commit}
          onAdd={() => open("settlement")}
          actions={available.settlement(room, role, { readOnly }, settlements)}
          itemActionsOf={(s) => available.settlementItem(s, role, { readOnly })}
          transferActionsOf={(t) => available.transfer(t, role, { readOnly })}
          correctionActionsOf={(c, list) =>
            available.correction(c, role, list, { readOnly })
          }
          readOnly={readOnly}
          repairTitleOf={(id) =>
            repairs.find((r) => r.id === id)?.title ?? "수리 건"
          }
          onOpenRepair={detail}
          candidates={
            <RepairCandidates
              repairs={repairs}
              settlements={settlements}
              role={role}
              readOnly={readOnly}
              onOpen={detail}
              onAct={commit}
              serverCandidates={room.settlement?.candidates}
              settlementId={room.settlement?.id}
              hiddenOpenIds={room.settlement?.sheet?.undecidedRepairIds}
            />
          }
        />
      )}
      <ActionDialog
        open={confirmAction !== null}
        title={
          confirmAction === "request"
            ? `${kindLabel(sessKind)} 점검 확인을 요청할까요?`
            : confirmAction === "finish-alone"
              ? `${kindLabel(sessKind)} 점검을 혼자 마칠까요?`
              : confirmAction === "lock-alone"
                ? `${kindLabel(sessKind)} 점검을 혼자 잠글까요?`
                : "하자 기록 없음으로 확인할까요?"
        }
        description={
          confirmAction === "request"
            ? requestConfirmText(reach)
            : confirmAction === "finish-alone"
              ? "상대 없이 혼자 남긴 기록으로 잠가요. 잠근 뒤 내용은 고치기로만 바로잡을 수 있어요."
              : confirmAction === "lock-alone"
                ? lockAloneDialogText(reach)
                : "남긴 하자가 없음을 확인하고 점검을 잠가요. 확인한 뒤에는 되돌릴 수 없어요."
        }
        submitLabel={
          confirmAction === "request"
            ? "확인 요청"
            : confirmAction === "finish-alone"
              ? "혼자 점검 완료"
              : confirmAction === "lock-alone"
                ? "혼자 점검 잠그기"
                : "하자 기록 없음 확인"
        }
        onClose={() => setConfirmAction(null)}
        onSubmit={async () => {
          if (confirmAction === "request") {
            const saved = await requestMoveInCheck()
            if (saved === false)
              return "요청을 처리하지 못했어요. 다시 시도해 주세요."
            return
          }
          if (confirmAction === "finish-alone") {
            const saved = await commit(
              notInSpec("점검 혼자 마치기"),
              `${kindLabel(sessKind)} 점검 혼자 마치기 · 혼자 남긴 기록(상대 없음)`,
              (d) => finishSoloInspection(d, roomId, sessKind, role),
            )
            if (saved === false)
              return "요청을 처리하지 못했어요. 다시 시도해 주세요."
            return
          }
          if (confirmAction === "lock-alone") {
            const saved = await commit(
              post(
                endpoints.inspectionAction(
                  inspectionIdIn(room, sessKind),
                  "lock-alone",
                ),
              ),
              `${kindLabel(sessKind)} 점검 혼자 잠그기 · 단독 기록`,
              (d) => lockInspectionAlone(d, roomId, role),
            )
            if (saved === false)
              return "요청을 처리하지 못했어요. 다시 시도해 주세요."
            return
          }
          if (confirmAction === "no-defects") {
            const saved = await commit(
              post(
                endpoints.inspectionAction(
                  inspectionIdIn(room, sessKind),
                  "confirm-all",
                ),
                // 하자 기록 없음은 본 항목이 없는 확인이에요(06 4-7 confirm-all 빈 목록)
                { items: [] },
              ),
              `${kindLabel(sessKind)} 점검 · 하자 기록 없음 확인`,
              (d) => confirmNoDefects(d, roomId, sessKind, role),
            )
            if (saved === false)
              return "요청을 처리하지 못했어요. 다시 시도해 주세요."
          }
        }}
      >
        {null}
      </ActionDialog>
    </>
  )
}
