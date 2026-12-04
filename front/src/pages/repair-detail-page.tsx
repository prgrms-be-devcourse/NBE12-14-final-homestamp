import type { RecordRequest } from "@/api/records"
import { useShownOnDisplay } from "@/features/link/use-shown-on-display"
import { isAlone } from "@/lib/repair-rules"
import { useEffect, useRef, useState, type ReactNode } from "react"
import { ClipboardCheck } from "lucide-react"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Empty, Status, Timeline } from "@/components/common/blocks"
import { Fold } from "@/components/common/fold"
import { Notice } from "@/components/common/notice"
import { monthDay } from "@/lib/words"
import { PhotoGallery } from "@/features/photo/photo-gallery"
import { RecordDescription } from "@/components/common/record-description"
import type {
  DemoState,
  Inspection,
  PartPhoto,
  Repair,
  Role,
  Room,
} from "@/data/demo"
import { hasAction, type RepairAction } from "@/api/actions"
import { useApi } from "@/api/hooks"
import { errorMessage } from "@/api/errors"
import { isNotFound } from "@/api/http-rooms"
import {
  ErrorState,
  LoadingState,
  NotFoundState,
} from "@/components/common/states"
import { CorrectionHistory } from "@/components/common/correction-box"
import { RepairDetail, type DetailTab } from "@/features/repair/repair-detail"
import { SentRequestsProvider } from "@/components/common/sent-line"
import {
  useRepairCase,
  type RepairCommand,
} from "@/features/repair/use-repair-case"
import {
  beforePhotos,
  hasErasablePhoto,
  splitWrong,
  visibleAfter,
  visibleBefore,
} from "@/features/repair/record-photos"
import { RepairActions, RepairBadges } from "@/features/repair/repair-status"
import {
  RepairCorrections,
  type RepairCorrectionsHandle,
  PhotoVisibility,
  WrongPhotos,
  RepairMaskedNotes,
} from "@/features/repair/repair-records"
import { CostAgreement } from "@/features/proposal/repair-discussions"
import { CauseNotes } from "@/features/repair/cause-notes"
import { ProgressNotes } from "@/features/repair/progress-notes"
import { RepairPayments } from "@/features/payment/repair-payments"
import { afterMasks, beforeMasks, type maskOf } from "@/lib/photo-privacy"
import { safeSharedText } from "@/lib/service-rules"
import { plainText } from "@/lib/plain-words"
import { ackText, sideName } from "@/lib/words"

// request는 06 4장의 주소(api/records), text·update는 목업이 서버 대신 쓰는 값이에요
type OnAction = (
  request: RecordRequest,
  text: string,
  update: (r: Repair) => void,
) => Promise<boolean> | void
const afterConfirmPhotos = (r: Repair) =>
  (r.notes || [])
    .filter((n) => n.kind.includes("확인 뒤 추가"))
    .reduce((s, n) => s + Number(n.text.match(/사진 (\d+)장/)?.[1] || 0), 0)

export interface RepairDetailPageProps {
  // 처음 그릴 때 쓰는 값. 수리 건 API가 응답하면 그 값으로 바뀌어요.
  r: Repair
  // 수리 건 API를 부를 때 쓰는 로그인 계정(가입 전 링크 열람이면 없음)
  accountId?: string
  // 공용 입력 창(수리 후 사진 등)이 이 수리 건을 바꾸면 올라가는 번호
  refreshTick?: number
  onNotify: (text: string) => void
  room: Room
  role: Role
  db: DemoState
  isGuest?: boolean
  readOnly: boolean
  onBack: () => void
  onAction: OnAction
  onOpenModal: (m: "after" | "repair") => void
  onRecur: (r: Repair) => void
  onOpenRepair: (id: string) => void
  canAddRepair: boolean
  partPhotos: PartPhoto[]
  inspections: Inspection[]
  renderPartPhoto: (p: PartPhoto) => ReactNode
  itemMasks: (i: Inspection) => ReturnType<typeof maskOf>[]
  moneyPrefill?: { from: Role; to: Role; amount: number }
  // 알림에서 열 때 처음 보일 탭(원인 설명 응답 → 진행·이력, 수리비 이견 → 수리비). 없으면 하자 기록
  initialTab?: DetailTab
  // 처음 탭을 한 번 쓰면 버려요(다음에 이 건을 다른 곳에서 열면 하자 기록부터)
  onInitialTabUsed?: () => void
  onPrefillUsed: () => void
  // 화면 기록에 없고 서버에서만 받는 수리 건(http 모드, 수리 건 목록 연결 전 #264). 받기 전에는 불러오는 중, 404면 '찾을 수 없음'
  serverOnly?: boolean
}

// S-12 수리 건 상세. 버튼은 서버가 준 availableActions로만 그려요(08 0장 원칙 6, 09 5장).
export function RepairDetailPage({
  r: initial,
  accountId,
  refreshTick = 0,
  onNotify,
  room,
  role,
  db,
  isGuest = false,
  readOnly,
  onBack,
  onAction,
  onOpenModal,
  onRecur,
  onOpenRepair,
  canAddRepair,
  partPhotos,
  inspections,
  renderPartPhoto,
  itemMasks,
  moneyPrefill,
  initialTab,
  onInitialTabUsed,
  onPrefillUsed,
  serverOnly = false,
}: RepairDetailPageProps) {
  const correctionsRef = useRef<RepairCorrectionsHandle>(null)
  // 상세 탭(지불 기록 미리 채움으로 들어오면 바로 수리비·지불 탭으로)
  const [tab, setTab] = useState<DetailTab>(
    moneyPrefill ? "money" : (initialTab ?? "record"),
  )
  useEffect(() => {
    if (initialTab) onInitialTabUsed?.()
  }, [initialTab, onInitialTabUsed])
  // 진행 상황 남기기 창 열기 신호와 수리 시작 뒤 이어서 묻기(테스트 피드백 12)
  const [noteToken, setNoteToken] = useState(0)
  const [askNote, setAskNote] = useState(false)
  const openProgressNote = () => {
    setTab("progress")
    setNoteToken((t) => t + 1)
  }
  const handleTabChange = (next: DetailTab) => {
    setTab(next)
    if (next !== "progress") setNoteToken(0)
  }
  // 수리 건은 API(GET /api/repair-cases/{id})로 읽고, 버튼은 응답의 availableActions로만 그려요.
  // 목업 동안은 다른 도메인(지불·고치기 등)이 기록을 바꾸면 db가 바뀌어 다시 불러와요.
  const { view, run, error } = useRepairCase(
    initial.id,
    isGuest || !accountId ? null : { accountId },
    db,
    refreshTick,
    initial.roomId,
  )
  // 모은 문자 링크의 남은 한 건이 이 수리 건이면, 이 수리 건을 받아 그린 뒤에만 열람(#678). 받지 못했으면 버려요
  useShownOnDisplay({
    accountId: isGuest ? "" : (accountId ?? ""),
    roomId: initial.roomId,
    screen: "repair",
    subjectId: initial.id,
    displayed: view?.repair.id === initial.id,
    failed: Boolean(error),
  })
  // 열린 응답 요청(waiting)은 목록에만 있어서(06 4-6) 목록에서 받은 값을 이어 붙여요. '내 차례'가 목록과 같게 보여요
  const r = view
    ? initial.waiting
      ? { ...view.repair, waiting: initial.waiting }
      : view.repair
    : initial
  const actions: RepairAction[] = isGuest ? [] : (view?.availableActions ?? [])
  const has = (a: RepairAction) => hasAction(actions, a)
  // 지불·고친 내용마다의 버튼도 api.actions가 줘요(수리 건 상세 응답 안의 값)
  const { actions: available } = useApi()
  // 수리 건 행동은 모두 이 함수로 API에 보내요. 성공하면 알림, 실패하면 문구를 돌려줘요.
  const command = async (call: RepairCommand) => {
    const e = await run(call)
    if (!e) onNotify("기록했어요.")
    return e
  }
  // 서버 경과에서 원인 설명·고친 내용·진행 상황(바뀐 상황 응답 RESPOND_SITUATION) 응답은 그 기록이 대상이라
  // (06 4장 timeline target) 이 수리 건의 ID로 찾아 붙여요(#359, #379 리뷰)
  const ownRefs = new Set([
    ...(r.causes || []).map((c) => c.id),
    ...(r.corrections || []).map((c) => c.id),
    ...(r.progressNotes || []).map((n) => n.id),
  ])
  const evs = db.events.filter(
    (e) =>
      e.roomId === r.roomId &&
      (!e.privateTo || (!isGuest && e.privateTo === role)) &&
      ((e.target?.kind === "repair" && e.target.id === r.id) ||
        (e.ref !== undefined && ownRefs.has(e.ref.id))) &&
      (!isGuest ||
        !/부담|금액|지불|비용|정산|원/.test(e.text.replace(r.title, ""))),
  )
  const canAct = !isGuest && !readOnly
  const before = beforePhotos(r, isGuest)
  // 사진 장 수는 그 사람이 실제로 보는 장 수로 세요. 링크 손님에게 전체 장 수를 보이면 숨긴 사진이 몇 장인지 드러나요(#922 리뷰)
  const beforeCount = isGuest
    ? r.hidden
      ? 0
      : before.main.length + before.wrong.length
    : r.photos.length
  const serverAfterPhotos =
    r.serverPhotos && r.afterPhotos
      ? splitWrong(
          r.afterPhotos.map((src, n) => ({
            src,
            redacted: r.serverPhotos?.[`a:${n}`]?.redacted,
          })),
          r.afterPhotos.flatMap((_, n) =>
            r.serverPhotos?.[`a:${n}`]?.wrong ? [n] : [],
          ),
        )
      : undefined
  const afterCount =
    isGuest && !serverAfterPhotos && r.afterRecords?.length
      ? r.afterRecords.reduce(
          (n, record) => n + visibleAfter(r, record.id, record.photos).length,
          0,
        )
      : (r.afterPhotos?.length ?? 0)
  const sameZoneItems = inspections.filter(
    (i) => i.roomId === room.id && i.kind === "in" && i.zone === r.zone,
  )
  const sameZonePhotos = partPhotos.filter(
    (p) => p.kind === "in" && p.zone === r.zone,
  )
  // 서버에서만 받는 건은 응답이 오기 전까지 빈 값으로 그리지 않아요(남의 수리 건·없는 건은 404, 06 4-6)
  if (serverOnly && !view) {
    if (error && isNotFound(error)) return <NotFoundState onHome={onBack} />
    if (error) return <ErrorState message={errorMessage(error)} />
    return <LoadingState />
  }
  return (
    // 내가 보낸 요청의 통지 상태 한 줄(06 4-9, NOTI-4). 수리 건을 다시 읽을 때(행동 뒤) 같이 다시 읽어요
    <SentRequestsProvider
      roomId={r.roomId}
      enabled={!isGuest && Boolean(accountId)}
      refreshKey={view}
    >
      <RepairDetail
        r={r}
        room={room}
        role={role}
        events={evs}
        isGuest={isGuest}
        readOnly={readOnly}
        activeTab={tab}
        onTabChange={handleTabChange}
        onReplyProgress={has("progress-notes") ? openProgressNote : undefined}
        backLabel={`${room.name} 수리 기록`}
        onBack={onBack}
        notices={
          <>
            <RepairBadges
              compact
              r={r}
              room={db.rooms.find((x) => x.id === r.roomId) || room}
              repairs={
                isGuest ? [] : db.repairs.filter((x) => x.roomId === r.roomId)
              }
              onOpenRepair={isGuest ? undefined : onOpenRepair}
            />
            {/* 공유를 그만둔 뒤에는 그 시각까지의 기록으로 보여요(03 6-6 9번, 06 4-6 asOf). 문장은 수리 목록과 같아요 */}
            {!isGuest && r.asOf && (
              <Notice>
                {`${monthDay(r.asOf)} 기준 기록이에요. 공유를 그만둔 뒤 상대가 남긴 것은 보이지 않아요.`}
              </Notice>
            )}
            {/* 돈·정산 기록을 이어 갈 수 있는 것은 거주 종료(정산 전)일 때만이에요. 정산 완료 뒤에는 읽기와 내려받기만(08 465, F-12) */}
            {!isGuest && room.status === "거주 종료" && (
              <Notice>
                거주 종료 시점의 수리 상태예요. 돈·정산 기록은 계속할 수 있어요.
              </Notice>
            )}
            {!isGuest && room.status === "정산 완료" && (
              <Notice>정산이 끝나 이 기록은 읽기와 내려받기만 돼요.</Notice>
            )}
          </>
        }
        gallery={
          <div className="repair-photo-groups">
            {/* 수리 전·후는 단계별 묶음으로 위아래에 둬요. 장마다 짝이 아니라서 같은 줄에 맞추지 않아요(모바일 2열 격자) */}
            <h3 className="mb-3 flex items-baseline gap-2 text-lg font-bold text-ink">
              수리 전 사진
              {beforeCount > 0 && (
                <span className="text-sm font-medium text-sub">
                  {beforeCount}장
                </span>
              )}
            </h3>
            {!isGuest ||
            (!r.hidden &&
              !(r.photos.length > 0 && !visibleBefore(r).length)) ? (
              <>
                <PhotoGallery
                  title={`${r.title} · 수리 전`}
                  photos={before.main}
                  masks={beforeMasks(r, isGuest)}
                  redacted={before.mainRedacted}
                  art={r.art}
                  description={
                    isGuest ? safeSharedText(r.description) : r.description
                  }
                  layout="strip"
                />
                <WrongPhotos photos={before.wrong} masks={before.wrongMasks} />
              </>
            ) : (
              <Empty text="등록한 사람이 링크에서 사진을 숨겼어요." />
            )}
            {(!isGuest || !r.hidden) && Boolean(r.afterPhotos?.length) && (
              <section>
                <h3 className="mt-6 mb-3 flex items-baseline gap-2 text-lg font-bold text-ink">
                  수리 후 사진
                  <span className="text-sm font-medium text-sub">
                    {afterCount}장
                  </span>
                </h3>
                {serverAfterPhotos && (
                  <>
                    <PhotoGallery
                      title={`${r.title} · 수리 후`}
                      photos={serverAfterPhotos.main.map(({ src }) => src)}
                      redacted={serverAfterPhotos.main.map(
                        ({ redacted }) => redacted,
                      )}
                      layout="strip"
                    />
                    <WrongPhotos
                      photos={serverAfterPhotos.wrong.map(({ src }) => src)}
                    />
                  </>
                )}
                {!serverAfterPhotos && r.afterRecords?.length
                  ? r.afterRecords.map((record) => (
                      <div key={record.id} className="after-record">
                        <h4>{record.title}</h4>
                        <p className="muted">
                          등록일 {record.at} · 등록자 {sideName(record.by)}
                        </p>
                        <PhotoGallery
                          title={record.title}
                          description={
                            isGuest
                              ? safeSharedText(record.description)
                              : record.description
                          }
                          photos={
                            isGuest
                              ? visibleAfter(r, record.id, record.photos)
                              : record.photos
                          }
                          masks={afterMasks(
                            r,
                            record.id,
                            record.photos,
                            isGuest,
                          )}
                          layout="strip"
                        />
                      </div>
                    ))
                  : null}
                {!serverAfterPhotos &&
                  Boolean(
                    r.afterPhotos?.some(
                      (photo) =>
                        !r.afterRecords?.some((record) =>
                          record.photos.includes(photo),
                        ),
                    ),
                  ) && (
                    <>
                      <p className="muted">
                        기존 수리 후 기록 · 등록일·등록자 정보 없음
                      </p>
                      <PhotoGallery
                        title={`${r.title} · 수리 후`}
                        photos={r.afterPhotos!.filter(
                          (photo) =>
                            !r.afterRecords?.some((record) =>
                              record.photos.includes(photo),
                            ),
                        )}
                        layout="strip"
                      />
                    </>
                  )}
              </section>
            )}
            <RepairMaskedNotes
              r={r}
              role={role}
              readOnly={!canAct}
              onAction={onAction}
            />
          </div>
        }
        description={
          <>
            <RecordDescription
              text={isGuest ? safeSharedText(r.description) : r.description}
            />
            {afterConfirmPhotos(r) > 0 && (
              <p className="fix-note">
                확인 뒤 추가한 사진 {afterConfirmPhotos(r)}장이 함께 있어요.
                추가한 내역은 경과에서 볼 수 있어요.
              </p>
            )}
          </>
        }
        actions={
          actions.length ? (
            <RepairActions
              r={r}
              room={room}
              role={role}
              actions={actions}
              onCommand={command}
              onRecur={onRecur}
              onStarted={() => setAskNote(true)}
              respondEvidence={
                before.main.length > 0 || r.description ? (
                  <div className="flex items-start gap-3">
                    {before.main.length > 0 && (
                      <div className="w-20 shrink-0">
                        <PhotoGallery
                          title={`${r.title} · 수리 전`}
                          photos={before.main}
                          masks={beforeMasks(r, isGuest)}
                          redacted={before.mainRedacted}
                          art={r.art}
                          layout="compact"
                        />
                      </div>
                    )}
                    <p className="m-0 min-w-0 text-sm text-sub">
                      {before.main.length > 0 && (
                        <span className="block">{`수리 전 사진 ${before.main.length}장`}</span>
                      )}
                      {r.description && (
                        <span className="line-clamp-2 text-ink">
                          {r.description}
                        </span>
                      )}
                    </p>
                  </div>
                ) : undefined
              }
            />
          ) : undefined
        }
        corrections={
          <RepairCorrections
            ref={correctionsRef}
            r={r}
            room={room}
            role={role}
            readOnly={readOnly}
            guest={isGuest}
            onAction={onAction}
            onCommand={command}
            correctionActionsOf={(c, list) =>
              available.correction(c, role, list, {
                guest: isGuest,
                readOnly,
              })
            }
          />
        }
        timeline={
          <>
            {!isGuest && (r.notifyLog?.length || r.linkViews) ? (
              <div className="note mb-4">
                <strong>상대에게 보낸 문자</strong>
                {r.notifyLog?.map((n, k) => (
                  <p key={k}>
                    ● {plainText(n.label)} · {n.at}
                  </p>
                ))}
                {/* 상대가 보충 요청·이견으로 이미 답했으면 기다리는 중이 아니에요. 그 답은 하자 줄 상태가 보여요 */}
                {r.ack === "확인됨" ? (
                  <p>● 상대가 확인했어요</p>
                ) : r.ack === "확인 대기" || r.ack === "상대 미확인" ? (
                  <p>○ 상대 확인 기다리는 중</p>
                ) : null}
                {/* 보냈어요는 문자 업체에 넘겼다는 사실이고 읽었다는 보장은 아니에요(00 개요, 06 사용자 말 표) */}
                <small className="muted block">
                  링크로 {r.linkViews || 0}번 봤어요 · 보냈어요는 문자가
                  나갔다는 뜻이고, 읽었는지는 알 수 없어요.
                </small>
              </div>
            ) : null}
            <Timeline compact events={evs} stripTitle={r.title} />
            <CorrectionHistory
              list={r.corrections || []}
              edits={r.edits}
              stageOf={(c) => r.waits?.[`fix:${c.id}`]}
              guest={isGuest}
            />
          </>
        }
        money={
          !isGuest ? (
            <CostAgreement
              repair={r}
              room={room}
              role={role}
              readOnly={readOnly}
              onAction={onAction}
              bare
            />
          ) : undefined
        }
        payments={
          !isGuest ? (
            <RepairPayments
              r={r}
              room={room}
              role={role}
              readOnly={readOnly}
              onAction={onAction}
              actionsOf={(p) =>
                available.payment(p, role, { guest: isGuest, readOnly })
              }
              correctionActionsOf={(c, list) =>
                available.correction(c, role, list, {
                  guest: isGuest,
                  readOnly,
                })
              }
              prefill={moneyPrefill}
              onPrefillUsed={onPrefillUsed}
              bare
            />
          ) : undefined
        }
        causes={
          !isGuest && (has("cause-notes") || Boolean(r.causes?.length)) ? (
            <CauseNotes
              repair={r}
              role={role}
              readOnly={!has("cause-notes")}
              onCommand={command}
            />
          ) : undefined
        }
        progress={
          !isGuest &&
          (r.status === "처리 중" ||
            has("progress-notes") ||
            has("ask-progress") ||
            (r.progressNotes?.length ?? 0) > 0) ? (
            <ProgressNotes
              repair={r}
              role={role}
              canNote={has("progress-notes")}
              canAsk={has("ask-progress")}
              onCommand={command}
              writeToken={noteToken}
              alone={isAlone(room)}
            />
          ) : undefined
        }
        sameZone={
          !isGuest &&
          (sameZoneItems.length > 0 || sameZonePhotos.length > 0) ? (
            <Fold
              title="같은 부위의 입주 기록"
              count={sameZoneItems.length + sameZonePhotos.length}
              icon={<ClipboardCheck size={16} />}
              className="mt-0 rounded-2xl"
            >
              <div className="space-y-3">
                {sameZonePhotos.map((p) => (
                  <div key={p.id}>{renderPartPhoto(p)}</div>
                ))}
                {sameZoneItems.map((i) => (
                  <div className="comparison-record" key={i.id}>
                    <PhotoGallery
                      title={i.title}
                      description={i.description}
                      photos={i.photos}
                      masks={itemMasks(i)}
                      art={i.art}
                      layout="compact"
                    />
                    <div>
                      <strong>{i.title}</strong>
                      <RecordDescription text={i.description} />
                      <Status>
                        {i.publication === "draft"
                          ? i.solo
                            ? "작성 중 · 혼자 남긴 기록"
                            : "작성 중"
                          : i.solo
                            ? "혼자 남긴 기록(상대 확인 없음)"
                            : ackText(i.ack)}
                      </Status>
                      {i.late && (
                        <small className="mt-2 block muted">
                          입주 후 등록 · 입주 당시 상태와 다를 수 있어요.
                        </small>
                      )}
                      {i.afterEnd && (
                        <small className="mt-2 block muted">
                          거주 종료 뒤 추가된 기록이에요.
                        </small>
                      )}
                    </div>
                  </div>
                ))}
              </div>
            </Fold>
          ) : undefined
        }
        photoSettings={
          !isGuest && (canAct || hasErasablePhoto(r)) ? (
            <PhotoVisibility
              r={r}
              role={role}
              onAction={onAction}
              readOnly={readOnly}
              open
            />
          ) : undefined
        }
        onEdit={
          has("corrections")
            ? () => correctionsRef.current?.openEdit()
            : undefined
        }
        onAddPhotos={
          has("photos") && (r.author === role || r.status === "처리 중")
            ? r.status === "처리 중"
              ? () => onOpenModal("after")
              : () => correctionsRef.current?.openPhotos()
            : undefined
        }
        onNewRepair={canAddRepair ? () => onOpenModal("repair") : undefined}
      />
      {/* 수리를 시작하면 다음 할 일을 이어서 물어요(설문처럼 한 장면씩, 테스트 피드백 12) */}
      <Dialog open={askNote} onOpenChange={(o) => !o && setAskNote(false)}>
        <DialogContent className="app-dialog max-w-[420px]">
          <DialogHeader>
            <DialogTitle>수리를 시작했어요</DialogTitle>
            <DialogDescription>
              지금 상태를 사진과 한 줄로 남겨 두면, 언제 무엇을 했는지 나중에
              바로 보여요.
            </DialogDescription>
          </DialogHeader>
          <div className="modal-footer">
            <Button variant="outline" onClick={() => setAskNote(false)}>
              나중에
            </Button>
            <Button
              onClick={() => {
                setAskNote(false)
                openProgressNote()
              }}
            >
              진행 상황 남기기
            </Button>
          </div>
        </DialogContent>
      </Dialog>
    </SentRequestsProvider>
  )
}
