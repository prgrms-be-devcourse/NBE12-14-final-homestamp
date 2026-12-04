package com.chilsuitjo.back.repair.service;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.RoomGate;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.Replay;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.correction.service.CorrectionQueryService;
import com.chilsuitjo.back.global.common.AckState;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.RequestView;
import com.chilsuitjo.back.notification.rule.RequestKind;
import com.chilsuitjo.back.notification.service.WaitQuery;
import com.chilsuitjo.back.payment.dto.PaymentsSeen;
import com.chilsuitjo.back.payment.service.PaymentDetailReader;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import com.chilsuitjo.back.photo.dto.PhotoTarget;
import com.chilsuitjo.back.photo.rule.PhotoTargetType;
import com.chilsuitjo.back.photo.service.PhotoService;
import com.chilsuitjo.back.proposal.dto.AgendaHead;
import com.chilsuitjo.back.proposal.dto.AgendaRef;
import com.chilsuitjo.back.proposal.dto.MoneyLine;
import com.chilsuitjo.back.proposal.dto.ProposalView;
import com.chilsuitjo.back.proposal.rule.AgendaKind;
import com.chilsuitjo.back.proposal.service.ProposalService;
import com.chilsuitjo.back.repair.dto.RepairCaseList;
import com.chilsuitjo.back.repair.dto.RepairCaseSummary;
import com.chilsuitjo.back.repair.dto.RepairMoneyFacts;
import com.chilsuitjo.back.repair.dto.StaleRepairCase;
import com.chilsuitjo.back.repair.entity.CauseNote;
import com.chilsuitjo.back.repair.entity.ProgressNote;
import com.chilsuitjo.back.repair.entity.RepairCase;
import com.chilsuitjo.back.repair.entity.RepairContent;
import com.chilsuitjo.back.repair.repository.CauseNoteRepository;
import com.chilsuitjo.back.repair.repository.ProgressNoteRepository;
import com.chilsuitjo.back.repair.repository.RepairAgendaHeadStore;
import com.chilsuitjo.back.repair.repository.RepairCaseRepository;
import com.chilsuitjo.back.repair.repository.RepairContentRepository;
import com.chilsuitjo.back.repair.repository.RepairStateStore;
import com.chilsuitjo.back.repair.rule.RepairSight;
import com.chilsuitjo.back.repair.rule.RepairState;
import com.chilsuitjo.back.repair.rule.RepairStatus;
import com.chilsuitjo.back.repair.rule.RepairTransitions;
import com.chilsuitjo.back.repair.rule.StaleRule;
import com.chilsuitjo.back.room.service.RoomAccessService;
import com.chilsuitjo.back.room.service.RoomQueryService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 호실의 수리 건 목록(06 4-6 {@code GET /api/rooms/{id}/repair-cases}, S-06 수리 탭). 읽기만 한다. 줄의 값은 상세({@link
 * RepairQueryService#detail})와 같은 판단으로 만든다.
 */
@Service
@RequiredArgsConstructor
public class RepairListService {

  /** 한 쪽의 기본 크기(06 4-0 "목록", {@code GET /api/rooms}와 같음). */
  public static final int DEFAULT_SIZE = 20;

  /** 한 쪽의 최대 크기. */
  public static final int MAX_SIZE = 100;

  /** 숨는 기록이 없을 때 쿼리에 넘기는 아주 먼 시각(모든 상대 측 기록이 보임). */
  private static final Instant NOTHING_HIDDEN = Instant.parse("9999-12-31T23:59:59Z");

  private final RepairCaseRepository cases;
  private final RepairContentRepository contents;
  private final CauseNoteRepository causeNotes;
  private final ProgressNoteRepository progressNotes;
  private final RepairStateStore store;
  private final RepairTransitions rules;
  private final RoomGateReader gates;
  private final RoomQueryService rooms;
  private final ActionReader actionReader;
  private final CorrectionQueryService corrections;
  private final ProposalService proposalService;
  private final PaymentDetailReader paymentDetails;
  private final PhotoService photos;
  private final RoomAccessService access;
  private final WaitQuery waits;
  private final StaleRule staleRule;
  private final Clock clock;

  /**
   * 이 호실의 수리 건, 새것부터 {@code size}개. 남의 호실은 {@code NOT_FOUND}(ROOM-2a), 틀린 커서·크기는 {@code
   * VALIDATION_FAILED}다. 보는 사람에게 보이지 않는 수리 건(상세가 {@code NOT_FOUND}인 건)의 ID를 커서로 줘도 틀린 커서와 같은 {@code
   * VALIDATION_FAILED}다(있는지 드러나지 않게, #289 리뷰).
   *
   * <p><b>보이는 범위는 상세와 같다</b>(03 6-6 9번, 불변식 18, {@link RepairSight}). 공유를 그만둔 뒤(어느 쪽이든, 제한이 살아 있을
   * 때)에는 그 시각을 {@code asOf}로 주고, 줄의 상태는 그 시각까지의 행동과 보는 사람 자신의 행동으로 다시 계산한다({@code Replay.fold}, 고친
   * 내용 응답 포함). 부담 상태는 돈 안건 장치가 같은 범위의 제안 행동과 지불 [맞아요]로 다시 계산한다({@code
   * ProposalService.statusAsSeen}, 상세와 같음), 부위 이름은 부위 목록과 같은 규칙이다({@code findPartAsSeenBy}). 상대가
   * 탈퇴했으면 상세처럼 다시 계산하지 않고({@code asOf} null) 탈퇴자가 자기가 그만둔 뒤 남긴 행동만 {@code lastActionAt}에서 뺀다(탈퇴 기준
   * 시각 {@code RoomParties.departedCutoff()}, decisions 2026-11-30 (라)). 상세가 {@code NOT_FOUND}인 건(공유
   * 중단 뒤 상대가 등록)은 쿼리에서 빼서 쪽 크기가 줄지 않는다. 꺼 둔 설비·가전의 건은 그대로 보인다.
   *
   * <p>행동은 이 쪽의 수리 건과 그 진행 상황·원인 설명·고친 내용이 대상인 것만 한 번에 읽는다(#289 리뷰: 호실 전체를 읽지 않음). 상세처럼 읽기 전용
   * {@code REPEATABLE_READ}로 읽어 한 쪽의 줄들이 한 시점을 보인다.
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public RepairCaseList list(UUID roomRecordId, UUID memberId, String cursor, int size) {
    if (size < 1 || size > MAX_SIZE) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    PartySide viewer = gate.side();
    RepairSight sight = store.sightFor(roomRecordId, viewer);
    Instant asOf = sight.asOf();
    Instant hiddenAfter =
        store.hiddenAfter(roomRecordId, counterpartOf(viewer)).orElse(NOTHING_HIDDEN);

    Limit limit = Limit.of(size + 1);
    List<RepairCase> page =
        cursor == null
            ? cases.findVisible(roomRecordId, viewer, hiddenAfter, limit)
            : afterCursor(roomRecordId, viewer, hiddenAfter, cursor, limit);
    boolean more = page.size() > size;
    List<RepairCase> shown = more ? page.subList(0, size) : page;
    List<RepairCaseList.Item> items =
        withCovers(
            roomRecordId,
            memberId,
            lines(roomRecordId, memberId, sight, shown, gate.settled()).stream()
                .map(Line::item)
                .toList());
    return new RepairCaseList(
        asOf, viewer, items, more ? shown.getLast().getId().toString() : null);
  }

  /**
   * 이 회원에게 보이는 호실의 수리 건 한 줄씩, 등록 순(퇴거 점검 나란히 보기 06 INSP-3b). 다른 도메인이 부르는 창구다(09 3장 "inspection →
   * repair"). 보이는 범위·보이는 판·상태·부위 이름은 {@link #list}와 같은 계산이라 상세와 같다(공유 중단 뒤 상대가 등록한 건은 빠짐, 불변식 18).
   * 사진은 상세와 같은 사진 창구로 한 번에 읽는다({@code PhotoService.cards}). 호실 당사자가 아니면 {@code NOT_FOUND}다.
   */
  @Transactional(readOnly = true)
  public List<RepairCaseSummary> summaries(UUID roomRecordId, UUID memberId) {
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    PartySide viewer = gate.side();
    RepairSight sight = store.sightFor(roomRecordId, viewer);
    Instant hiddenAfter =
        store.hiddenAfter(roomRecordId, counterpartOf(viewer)).orElse(NOTHING_HIDDEN);
    List<RepairCase> shown =
        cases.findVisible(roomRecordId, viewer, hiddenAfter, Limit.unlimited()).reversed();
    List<Line> lines = lines(roomRecordId, memberId, sight, shown, gate.settled());
    if (lines.isEmpty()) {
      return List.of();
    }
    Map<PhotoTarget, List<PhotoCard>> cards =
        photos.cards(
            access.require(roomRecordId, memberId),
            lines.stream()
                .<PhotoTarget>map(
                    line -> new PhotoTarget.Ref(PhotoTargetType.REPAIR_CASE, line.item().id()))
                .toList());
    return lines.stream()
        .map(line -> {
          RepairCaseList.Item item = line.item();
          return new RepairCaseSummary(
              item.id(),
              line.roomPartId(),
              item.content().partName(),
              item.content().title(),
              item.status(),
              item.defect().ack(),
              item.createdAt(),
              cards.getOrDefault(
                  new PhotoTarget.Ref(PhotoTargetType.REPAIR_CASE, item.id()), List.of()));
        })
        .toList();
  }

  /**
   * 호실마다 이 회원에게 보이는 진행 중인 수리 건 수(탈퇴 전 안내 KEEP-4e의 "진행 중인 건", #461·#552). 다른 도메인이 부르는 창구다(09 3장
   * "auth → repair"). 받은 호실은 모두 결과에 들어간다(0건 호실 포함, 같은 호실을 두 번 주면 한 번). 합계는 부르는 쪽이 더한다.
   *
   * <ul>
   *   <li>"진행 중" = 목록 줄과 같은 보이는 상태가 {@code DONE}이 아닌 건. 한쪽만 확인한 종료({@code CLOSE_WAIT})도 센다. {@code
   *       DONE}이지만 수리비가 남은 건은 돈 쪽 몫이라 세지 않는다
   *   <li>보이는 범위·상태는 {@link #list}와 같은 계산이다: 공유 중단 뒤 상대가 등록한 건은 빠지고, 공유를 그만둔 뒤({@code asOf})에는 그
   *       시각까지의 행동과 보는 사람 자신의 행동으로 상태를 다시 계산한다. 그래서 목록에 보이는 건과 수가 같다
   *   <li>호실마다 당사자를 확인한다. 당사자가 아닌 호실이 섞이면 {@code NOT_FOUND}다(부르는 쪽 버그라 0으로 두지 않음)
   *   <li>호실 단계({@code SETTLED}·상대 탈퇴)는 보지 않는다. 부르는 쪽이 거른 뒤 넘긴다. 줄(부위 이름·사진)은 만들지 않는다
   * </ul>
   */
  @Transactional(readOnly = true)
  public Map<UUID, Integer> openCounts(Collection<UUID> roomRecordIds, UUID memberId) {
    Map<UUID, Integer> counts = new LinkedHashMap<>();
    for (UUID roomRecordId : roomRecordIds) {
      if (!counts.containsKey(roomRecordId)) {
        counts.put(roomRecordId, openCount(roomRecordId, memberId));
      }
    }
    return counts;
  }

  private int openCount(UUID roomRecordId, UUID memberId) {
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    PartySide viewer = gate.side();
    RepairSight sight = store.sightFor(roomRecordId, viewer);
    Instant hiddenAfter =
        store.hiddenAfter(roomRecordId, counterpartOf(viewer)).orElse(NOTHING_HIDDEN);
    List<RepairCase> shown =
        cases.findVisible(roomRecordId, viewer, hiddenAfter, Limit.unlimited());
    if (sight.asOf() == null) {
      // 고정되지 않았으면 상태 행이 원본이다(목록 줄과 같음). 행동을 읽지 않는다
      return (int) shown.stream().filter(row -> row.getStatus() != RepairStatus.DONE).count();
    }
    if (shown.isEmpty()) {
      return 0;
    }
    List<UUID> caseIds = shown.stream().map(RepairCase::getId).toList();
    Map<UUID, List<ActionEntry>> historyByCase =
        historyByCase(List.of(roomRecordId), caseIds, progressNotes.findByRepairCaseIdIn(caseIds));
    int open = 0;
    for (RepairCase row : shown) {
      List<ActionEntry> visible = visibleHistory(historyByCase, row, sight);
      if (replay(row, visible).status() != RepairStatus.DONE) {
        open++;
      }
    }
    return open;
  }

  /**
   * 진행 기록이 속한 수리 건(홈 "내가 답할 것"의 바뀐 상황 확인 줄을 수리 상세로 보낼 때, #510). 바뀐 상황 확인 요청의 대상은 진행 기록이라 요청만으로는 수리
   * 건을 알 수 없다. 그 호실 당사자만 부른다(아니면 {@code NOT_FOUND}). 그 호실의 진행 기록이 아니면 빈 값이다. 보이는 범위는 따로 보지 않는다: 수리
   * 건 ID만 주고, 상세를 열 때 수리 상세 API가 그대로 거른다.
   */
  @Transactional(readOnly = true)
  public Optional<UUID> repairCaseOfProgressNote(
      UUID roomRecordId, UUID memberId, UUID progressNoteId) {
    gates.read(roomRecordId, Actor.member(memberId));
    return progressNotes
        .findByIdAndRoomRecordId(progressNoteId, roomRecordId)
        .map(ProgressNote::getRepairCaseId);
  }

  /**
   * 이 호실들 가운데 상태 행이 처리 완료({@code DONE})·종료 확인 대기({@code CLOSE_WAIT})인 수리 건이 있는 호실(홈 {@code
   * moneyLeft}, #369·#679). 한 번의 조회로 호실 수와 상관없이 읽는다. 여기 없는 호실은 {@link #moneyFacts}도 빈 목록이라 부르는 쪽이
   * 건너뛸 수 있다. 다만 공유를 그만둔 호실({@code asOf})은 보이는 상태가 상태 행과 다를 수 있어 이 거르기를 쓰지 않는다.
   */
  public Set<UUID> roomsWithMoneyCandidates(Collection<UUID> roomRecordIds) {
    if (roomRecordIds.isEmpty()) {
      return Set.of();
    }
    return Set.copyOf(
        cases.findRoomsWithMoneyCandidates(
            roomRecordIds, RepairStatus.DONE, RepairStatus.CLOSE_WAIT));
  }

  /**
   * 이 호실에서 돈이 남았는지 볼 수리 건의 돈 사실(홈 "수리비 정리가 남은 수리 건", 06 MONEY-5, #594). 다른 도메인이 부르는 창구다(정산의 {@code
   * MoneyLeftQuery}, 09 3장 "settlement → repair"). 판단은 부르는 쪽이 한다. 호실 당사자가 아니면 {@code NOT_FOUND}다.
   *
   * <ul>
   *   <li>후보는 목록 줄과 같은 보이는 상태가 처리 완료({@code DONE})이거나 종료 확인 대기({@code CLOSE_WAIT})인 건이다(06
   *       MONEY-5a: 처리 완료, "종료 요청됨 · 상대 답 없음"). 종료 확인에 상대가 아직 안 됐어요로 답하면 처리 중으로 돌아가 빠진다
   *   <li>보이는 범위·상태는 {@link #list}와 같은 계산이다. 공유를 그만둔 뒤({@code asOf})에는 합의한 안과 지불 응답도 상세의 돈 영역처럼 그
   *       시각까지의 행동으로 다시 정한다({@code ProposalService.headAsSeen}, {@code PaymentDetailReader.asSeen})
   *   <li>호실 단계(정산 완료 등)는 보지 않는다. 부르는 쪽(홈)이 고른 호실만 부른다
   * </ul>
   *
   * @return 후보 수리 건마다 하나, 등록 순
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<RepairMoneyFacts> moneyFacts(UUID roomRecordId, UUID memberId) {
    return moneyFactsOf(roomRecordId, memberId, true);
  }

  /**
   * 정산 후보를 셀 수리 건의 돈 사실(06 SET-2a, 4-8 {@code candidates}, #487). 다른 도메인이 부르는 창구다(정산의 {@code
   * SettlementQueryService}). {@link #moneyFacts}와 같은 보이는 범위·같은 시점이지만 수리 상태로 거르지 않는다: 거주 종료 뒤에는 수리
   * 상태가 멈춰도 돈 행동은 되므로(03 "상태별로 할 수 있는 일"), 처리 중으로 멈춘 수리 건의 돈도 정산에 올라야 한다. 올릴지는 부르는 쪽이 돈 상태와 지불 기록으로
   * 정한다. 호실 당사자가 아니면 {@code NOT_FOUND}다.
   *
   * @return 보이는 수리 건마다 하나, 등록 순
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<RepairMoneyFacts> settlementMoneyFacts(UUID roomRecordId, UUID memberId) {
    return moneyFactsOf(roomRecordId, memberId, false);
  }

  /**
   * 수리 건 하나의 지금 돈 사실(보이는 범위로 거르지 않음). 정산 항목을 수리 건 금액에 다시 맞출 때(06 SET-2c) settlement가 원인 행동의 트랜잭션
   * 안에서 부른다. 누가 보는지와 상관없는 서버 값이라 지금 head의 합의한 줄과 같이 확인한 지불 모두를 쓴다. 다른 호실의 수리 건이면 비어 있다.
   */
  public Optional<RepairMoneyFacts> currentMoneyFacts(UUID roomRecordId, UUID repairCaseId) {
    Optional<RepairCase> row = cases.findByIdAndRoomRecordId(repairCaseId, roomRecordId);
    if (row.isEmpty()) {
      return Optional.empty();
    }
    RepairCase repairCase = row.get();
    AgendaRef agenda = new AgendaRef(AgendaKind.REPAIR_BURDEN, repairCaseId);
    List<MoneyLine> agreed = List.of();
    UUID agreedId = repairCase.getAgreedProposalId();
    if (agreedId != null) {
      agreed =
          proposalService.views(roomRecordId, agenda).stream()
              .filter(view -> view.id().equals(agreedId))
              .findFirst()
              .map(ProposalView::lines)
              .orElseThrow(
                  () -> new IllegalStateException("head가 가리키는 합의한 안이 없어요: " + repairCaseId));
    }
    PaymentsSeen paid =
        paymentDetails.asSeen(
            roomRecordId, repairCaseId, PartySide.TENANT, (side, at) -> true, false);
    return Optional.of(
        new RepairMoneyFacts(
            repairCaseId,
            repairCase.getMoneyStatus(),
            agreed,
            paid.confirmed(),
            !paid.payments().isEmpty()));
  }

  private List<RepairMoneyFacts> moneyFactsOf(
      UUID roomRecordId, UUID memberId, boolean finishedOnly) {
    RoomGate gate = gates.read(roomRecordId, Actor.member(memberId));
    PartySide viewer = gate.side();
    RepairSight sight = store.sightFor(roomRecordId, viewer);
    boolean recount = sight.asOf() != null;
    Instant hiddenAfter =
        store.hiddenAfter(roomRecordId, counterpartOf(viewer)).orElse(NOTHING_HIDDEN);
    List<RepairCase> shown =
        cases.findVisible(roomRecordId, viewer, hiddenAfter, Limit.unlimited()).reversed();
    List<RepairMoneyFacts> facts = new ArrayList<>();
    for (Line line : lines(roomRecordId, memberId, sight, shown, gate.settled())) {
      RepairCaseList.Item item = line.item();
      if (finishedOnly
          && item.status() != RepairStatus.DONE
          && item.status() != RepairStatus.CLOSE_WAIT) {
        continue;
      }
      UUID id = item.id();
      AgendaRef agenda = new AgendaRef(AgendaKind.REPAIR_BURDEN, id);
      AgendaHead head =
          recount
              ? proposalService.headAsSeen(
                  roomRecordId,
                  agenda,
                  sight::sees,
                  RepairProposalTotals.fromPayments(
                      paymentDetails.confirmedTotalsAsSeen(roomRecordId, id, sight::sees)))
              : proposalService.currentHead(roomRecordId, agenda, sight::sees);
      List<MoneyLine> agreed = List.of();
      if (head.agreedProposalId() != null) {
        agreed =
            proposalService.views(roomRecordId, agenda).stream()
                .filter(view -> view.id().equals(head.agreedProposalId()))
                .findFirst()
                .map(ProposalView::lines)
                .orElseThrow(() -> new IllegalStateException("head가 가리키는 합의한 안이 없어요: " + id));
      }
      PaymentsSeen paid = paymentDetails.asSeen(roomRecordId, id, viewer, sight::sees, recount);
      facts.add(
          new RepairMoneyFacts(
              id, item.money().status(), agreed, paid.confirmed(), !paid.payments().isEmpty()));
    }
    return List.copyOf(facts);
  }

  /**
   * 이 호실에서 오래 멈춘 수리 건(홈 "오래 멈춘 건", 06 REP-6a·6e, #370 B-2). 다른 도메인이 부르는 창구다(홈, D). 마지막 당사자 행동이 오래된
   * 것부터, 같으면 ID 순이다. 호실 당사자가 아니면 {@code NOT_FOUND}다.
   *
   * <ul>
   *   <li>기준은 {@link StaleRule}: 처리 중, 또는 시작 전이면서 하자가 보충 요청됨인 건 가운데 {@code lastActionAt}에서 {@code
   *       repair.stale-after}가 지난 건
   *   <li>보이는 범위·판·부위 이름·{@code lastActionAt}은 {@link #list}와 같은 계산이다(상대가 탈퇴했으면 탈퇴자가 중단 동안 남긴 행동은
   *       빠짐)
   *   <li>공유를 그만둔 뒤(어느 쪽이든, 제한이 살아 있을 때, {@code asOf})에는 빈 목록이다. 진행 상황 묻기가 공유 중단 동안 허용되지 않아 홈의 [진행
   *       상황 묻기]를 누를 수 없고, {@code lastActionAt}이 중단 시각에 묶여 날수만 늘어나기 때문이다
   *   <li>호실 단계(거주 중만)는 보지 않는다. 부르는 쪽(홈)이 거주 중인 호실만 부른다
   * </ul>
   */
  @Transactional(readOnly = true)
  public List<StaleRepairCase> stale(UUID roomRecordId, UUID memberId) {
    PartySide viewer = gates.read(roomRecordId, Actor.member(memberId)).side();
    return staleIn(Map.of(roomRecordId, viewer), memberId).get(roomRecordId);
  }

  /**
   * {@link #stale}을 여러 호실에 한 번에(홈 "오래 멈춘 건", #679). 호실마다 값은 {@link #stale}과 같고, 호실 수와 상관없이 같은 수의
   * 조회로 읽는다. 받은 호실은 모두 결과에 들어간다(없으면 빈 목록).
   *
   * <ul>
   *   <li>후보 상태({@link StaleRule#reasonOf})인 수리 건을 먼저 한 번에 읽는다. 후보가 없는 호실은 더 읽지 않고 빈 목록이다. 이때는 당사자
   *       확인도 하지 않으니 부르는 쪽이 자기 호실만 넘긴다
   *   <li>후보가 있는 호실은 이 회원이 그 측 자리의 당사자인지 본다. 아니면 {@code NOT_FOUND}
   *   <li>보이는 범위·판·부위 이름·{@code lastActionAt}·공유 중단 뒤 빈 목록은 {@link #stale}의 설명과 같다
   *   <li>호실 단계(거주 중만)는 보지 않는다. 부르는 쪽(홈)이 거주 중인 호실만 넘긴다
   * </ul>
   *
   * @param viewerByRoom 호실 → 이 회원의 측
   */
  @Transactional(readOnly = true)
  public Map<UUID, List<StaleRepairCase>> staleIn(
      Map<UUID, PartySide> viewerByRoom, UUID memberId) {
    Map<UUID, List<StaleRepairCase>> result = new LinkedHashMap<>();
    viewerByRoom.keySet().forEach(roomRecordId -> result.put(roomRecordId, List.of()));
    if (viewerByRoom.isEmpty()) {
      return result;
    }
    List<RepairCase> candidates =
        cases.findStaleCandidatesIn(
            viewerByRoom.keySet(),
            RepairStatus.IN_PROGRESS,
            RepairStatus.NOT_STARTED,
            AckState.NEED_MORE);
    if (candidates.isEmpty()) {
      return result;
    }
    Map<UUID, PartySide> candidateRooms = new LinkedHashMap<>();
    candidates.forEach(
        row -> candidateRooms.put(row.getRoomRecordId(), viewerByRoom.get(row.getRoomRecordId())));
    Map<UUID, RepairStateStore.RoomSight> roomSights = store.sightsFor(candidateRooms, memberId);
    Map<UUID, RepairSight> sights = new HashMap<>();
    List<RepairCase> shown = new ArrayList<>();
    for (RepairCase row : candidates) {
      UUID roomRecordId = row.getRoomRecordId();
      RepairStateStore.RoomSight seen = roomSights.get(roomRecordId);
      if (seen.sight().asOf() != null) {
        // 공유를 그만둔 뒤에는 빈 목록이다
        continue;
      }
      Instant hiddenAfter =
          seen.counterpartHiddenAfter() == null ? NOTHING_HIDDEN : seen.counterpartHiddenAfter();
      // 목록 쿼리(findVisible)와 같은 숨김. 고정되지 않았으니 줄의 상태는 상태 행 그대로라 상태로 먼저 거른다
      if ((row.getCreatedBySide() == candidateRooms.get(roomRecordId)
              || !row.getCreatedAt().isAfter(hiddenAfter))
          && StaleRule.reasonOf(row.getStatus(), row.getDefectAck()).isPresent()) {
        shown.add(row);
        sights.put(roomRecordId, seen.sight());
      }
    }
    Map<UUID, UUID> roomOfCase = new HashMap<>();
    shown.forEach(row -> roomOfCase.put(row.getId(), row.getRoomRecordId()));
    Instant now = clock.instant();
    Map<UUID, List<StaleRepairCase>> byRoom = new HashMap<>();
    for (Line line : lines(memberId, sights, shown, false, false)) {
      RepairCaseList.Item item = line.item();
      if (!staleRule.isStale(item.lastActionAt(), now)) {
        continue;
      }
      byRoom
          .computeIfAbsent(roomOfCase.get(item.id()), id -> new ArrayList<>())
          .add(
              new StaleRepairCase(
                  item.id(),
                  item.content().no(),
                  item.content().title(),
                  item.content().partName(),
                  StaleRule.reasonOf(item.status(), item.defect().ack()).orElseThrow(),
                  item.lastActionAt()));
    }
    byRoom.forEach((roomRecordId, lines) ->
        result.put(
            roomRecordId,
            lines.stream()
                .sorted(
                    Comparator.comparing(StaleRepairCase::lastActionAt)
                        .thenComparing(StaleRepairCase::repairCaseId))
                .toList()));
    return result;
  }

  /** 목록 한 줄과 그 줄의 보이는 판 부위(목록 응답 {@code content.roomPartId}와 같은 값, 나란히 보기도 쓴다). */
  private record Line(RepairCaseList.Item item, UUID roomPartId) {}

  /**
   * 줄마다 대표 사진(06 4-6 {@code coverPhotoId})을 채운다. 사진은 상세와 같은 사진 창구로 이 쪽의 건만 한 번에 읽고({@code
   * PhotoService.cards}, {@link #summaries}와 같음), 지우지 않은 사진 중 표시 순서가 가장 앞선 한 장을 고른다. 보이는 사진이 없으면
   * null이다.
   */
  private List<RepairCaseList.Item> withCovers(
      UUID roomRecordId, UUID memberId, List<RepairCaseList.Item> items) {
    if (items.isEmpty()) {
      return items;
    }
    Map<PhotoTarget, List<PhotoCard>> cards =
        photos.cards(
            access.require(roomRecordId, memberId),
            items.stream()
                .<PhotoTarget>map(
                    item -> new PhotoTarget.Ref(PhotoTargetType.REPAIR_CASE, item.id()))
                .toList());
    return items.stream()
        .map(item ->
            item.withCoverPhotoId(
                cards
                    .getOrDefault(
                        new PhotoTarget.Ref(PhotoTargetType.REPAIR_CASE, item.id()), List.of())
                    .stream()
                    .filter(card -> card.erased() == null)
                    .min(Comparator.comparingInt(PhotoCard::sortOrder))
                    .map(PhotoCard::id)
                    .orElse(null)))
        .toList();
  }

  /**
   * 한 호실의 보이는 수리 건들의 줄({@link #list}·{@link #summaries}·돈 사실이 같이 쓴다). 줄마다 응답 요청({@code waiting})도
   * 채운다.
   */
  private List<Line> lines(
      UUID roomRecordId,
      UUID memberId,
      RepairSight sight,
      List<RepairCase> shown,
      boolean settled) {
    return lines(memberId, Map.of(roomRecordId, sight), shown, settled, true);
  }

  /**
   * 보이는 수리 건들의 줄. 행동·판·부위 이름은 이 건들 것만 호실 수와 상관없이 한 번에 읽는다(#679). 공유를 그만둔 호실의 줄은 다시 계산한 판의 부위라 부위
   * 이름을 줄마다 읽는다.
   *
   * @param sights 수리 건이 있는 호실마다 보는 사람의 보이는 범위
   * @param withWaiting 줄의 {@code waiting}을 채울지. 채우면 호실마다 응답 요청을 읽는다. 채우지 않으면 빈 목록이다(오래 멈춘 건은 쓰지 않음)
   */
  private List<Line> lines(
      UUID memberId,
      Map<UUID, RepairSight> sights,
      List<RepairCase> shown,
      boolean settled,
      boolean withWaiting) {
    if (shown.isEmpty()) {
      return List.of();
    }

    List<UUID> caseIds = shown.stream().map(RepairCase::getId).toList();
    List<UUID> roomIds = shown.stream().map(RepairCase::getRoomRecordId).distinct().toList();
    List<ProgressNote> notesOfPage = progressNotes.findByRepairCaseIdIn(caseIds);
    Map<UUID, List<ActionEntry>> historyByCase = historyByCase(roomIds, caseIds, notesOfPage);
    Map<UUID, List<RepairCaseList.Waiting>> waitingByCase = new HashMap<>();
    if (withWaiting) {
      for (UUID roomRecordId : roomIds) {
        if (sights.get(roomRecordId).asOf() == null) {
          waitingByCase.putAll(waitingByCase(roomRecordId, caseIds, notesOfPage));
        }
      }
    }
    Map<UUID, Map<Integer, RepairContent>> contentsByCase = new HashMap<>();
    for (RepairContent content : contents.findByRepairCaseIdIn(caseIds)) {
      contentsByCase
          .computeIfAbsent(content.getRepairCaseId(), id -> new HashMap<>())
          .put(content.getNo(), content);
    }
    // 고정되지 않은 줄은 지금 판의 부위라 미리 한 번에 읽는다. 고정된 줄은 line()이 다시 계산한 판의 부위를 읽는다
    Map<UUID, Set<UUID>> currentParts = new HashMap<>();
    for (RepairCase row : shown) {
      if (sights.get(row.getRoomRecordId()).asOf() == null) {
        Map<Integer, RepairContent> ofCase = contentsByCase.get(row.getId());
        int no = currentNo(row, ofCase);
        currentParts
            .computeIfAbsent(row.getRoomRecordId(), id -> new HashSet<>())
            .add(ofCase.get(no).getRoomPartId());
      }
    }
    Map<UUID, String> partNames = new HashMap<>();
    rooms
        .findPartsAsSeenBy(memberId, currentParts)
        .forEach((partId, part) -> partNames.put(partId, part.name()));

    List<Line> lines = new ArrayList<>();
    for (RepairCase row : shown) {
      RepairSight sight = sights.get(row.getRoomRecordId());
      List<ActionEntry> visible = visibleHistory(historyByCase, row, sight);
      lines.add(
          line(
              row,
              visible,
              sight,
              memberId,
              contentsByCase.get(row.getId()),
              partNames,
              waitingByCase.getOrDefault(row.getId(), List.of()),
              settled));
    }
    return List.copyOf(lines);
  }

  private Line line(
      RepairCase row,
      List<ActionEntry> visible,
      RepairSight sight,
      UUID memberId,
      Map<Integer, RepairContent> contentsOfCase,
      Map<UUID, String> partNames,
      List<RepairCaseList.Waiting> waiting,
      boolean settled) {
    List<ActionEntry> caseActions =
        visible.stream().filter(entry -> isRepairCaseTarget(entry, row.getId())).toList();
    // 고정되지 않았으면 상세처럼 상태 행이 원본이고, 고정됐으면 보이는 행동으로 다시 계산한다
    RepairState replayed = sight.asOf() == null ? null : replay(row, visible);
    int contentNo = replayed == null ? currentNo(row, contentsOfCase) : replayed.contentNo();
    RepairContent content = contentsOfCase == null ? null : contentsOfCase.get(contentNo);
    if (content == null) {
      throw new IllegalStateException("보이는 판이 없어요: " + row.getId());
    }
    String partName =
        partNames.computeIfAbsent(
            content.getRoomPartId(),
            partId -> rooms.findPartAsSeenBy(row.getRoomRecordId(), partId, memberId).name());
    Instant lastActionAt =
        visible.stream()
            .filter(entry -> entry.actorSide() != null)
            .map(ActionEntry::createdAt)
            .max(Instant::compareTo)
            .orElse(row.getCreatedAt());
    RepairCaseList.Item item =
        new RepairCaseList.Item(
            row.getId(),
            row.getCreatedBySide(),
            row.getCreatedAt(),
            new RepairCaseList.Content(
                content.getNo(), content.getRoomPartId(), partName, content.getTitle()),
            replayed == null ? row.getStatus() : replayed.status(),
            lastActionAt,
            replayed == null
                ? RepairStateStore.closeRequestedBy(row, caseActions)
                : replayed.closeRequestedBy(),
            replayed == null ? row.getClosedBy() : replayed.closedBy(),
            new RepairCaseList.Defect(replayed == null ? row.getDefectAck() : replayed.defectAck()),
            new RepairCaseList.Money(
                (replayed == null
                        ? row.getMoneyStatus()
                        : RepairAgendaHeadStore.toMoneyStatus(
                            proposalService.statusAsSeen(
                                row.getRoomRecordId(),
                                new AgendaRef(AgendaKind.REPAIR_BURDEN, row.getId()),
                                sight::sees,
                                RepairProposalTotals.fromPayments(
                                    paymentDetails.confirmedTotalsAsSeen(
                                        row.getRoomRecordId(), row.getId(), sight::sees)))))
                    .forDisplay(settled)),
            waiting,
            null);
    return new Line(item, content.getRoomPartId());
  }

  /**
   * 이 쪽 수리 건마다 열린 응답 요청(06 4-6 {@code waiting}). {@code WaitQuery.awaiting}은 "이 측이 답할 것"만 주므로 두 측을
   * 모두 불러 "내 차례"와 "○○ 님 확인 기다림"을 함께 담는다. 호실 단위라 종류·대상이 섞여 나와서, 대상이 그 수리 건이거나 그 건의 진행 상황인 것만 고르고 지불이
   * 대상인 금액 확인({@code AMOUNT_CONFIRM})은 뺀다(돈 쪽은 {@code money.status}·상세·홈에서). 순서는 연 시각, 같으면 종류다.
   *
   * <p>공유를 그만둔 뒤({@code asOf})에는 부르지 않고 빈 목록이다(#339): 공유 중단으로 걸려 있던 일반 확인 요청은 닫히고 그만둔 사람에게는 새 요청을
   * 만들지 않으며(03 1-4), 그 시각에 열려 있던 요청을 보여 주면 지금 누를 수 없는 버튼과 어긋난다.
   */
  private Map<UUID, List<RepairCaseList.Waiting>> waitingByCase(
      UUID roomRecordId, List<UUID> caseIds, List<ProgressNote> notesOfPage) {
    Set<UUID> pageCases = new HashSet<>(caseIds);
    Map<UUID, UUID> caseOfProgressNote = new HashMap<>();
    for (ProgressNote note : notesOfPage) {
      caseOfProgressNote.put(note.getId(), note.getRepairCaseId());
    }
    List<RequestView> open = new ArrayList<>();
    for (PartySide side : PartySide.values()) {
      open.addAll(waits.awaiting(roomRecordId, side));
    }
    open.sort(
        Comparator.comparing(RequestView::openedAt).thenComparing(view -> view.kind().name()));
    Map<UUID, List<RepairCaseList.Waiting>> byCase = new HashMap<>();
    for (RequestView view : open) {
      if (view.kind() == RequestKind.AMOUNT_CONFIRM) {
        continue;
      }
      UUID caseId =
          switch (view.target().kind()) {
            case REPAIR_CASE -> pageCases.contains(view.target().id()) ? view.target().id() : null;
            case PROGRESS_NOTE -> caseOfProgressNote.get(view.target().id());
            default -> null;
          };
      if (caseId != null) {
        byCase
            .computeIfAbsent(caseId, id -> new ArrayList<>())
            .add(
                new RepairCaseList.Waiting(
                    view.kind(),
                    view.answeringSide(),
                    view.status(),
                    view.dueAt(),
                    view.soloReason()));
      }
    }
    return byCase;
  }

  /**
   * 호실 행동을 수리 건마다 나눈다({@code room_seq} 순 그대로). 이 건의 행동은 수리 건이 대상인 행동과, 그 건의 진행 상황·원인 설명·고친 내용이 대상인
   * 행동이다({@code lastActionAt}, 03 G "멈춘 기간", decisions 2026-11-26). 수리비(제안·지불)는 돈 쪽 행동이라 넣지 않는다.
   */
  private Map<UUID, List<ActionEntry>> historyByCase(
      List<UUID> roomIds, List<UUID> caseIds, List<ProgressNote> notesOfPage) {
    Set<UUID> pageCases = new HashSet<>(caseIds);
    List<ActionTarget> targets = new ArrayList<>();
    Map<UUID, UUID> caseOfNote = new HashMap<>();
    for (UUID caseId : caseIds) {
      targets.add(ActionTarget.repairCase(caseId));
    }
    // 고친 내용 응답·거두기는 대상이 고친 내용이다(고치기 자체는 대상이 수리 건)
    corrections
        .repairCaseIdsByCorrection(caseIds)
        .forEach((correctionId, caseId) -> {
          if (pageCases.contains(caseId)) {
            caseOfNote.put(correctionId, caseId);
            targets.add(ActionTarget.correctionRequest(correctionId));
          }
        });
    for (CauseNote note : causeNotes.findByRepairCaseIdIn(caseIds)) {
      caseOfNote.put(note.getId(), note.getRepairCaseId());
      targets.add(ActionTarget.of(TargetKind.CAUSE_NOTE, note.getId()));
    }
    for (ProgressNote note : notesOfPage) {
      caseOfNote.put(note.getId(), note.getRepairCaseId());
      targets.add(ActionTarget.of(TargetKind.PROGRESS_NOTE, note.getId()));
    }
    Map<UUID, List<ActionEntry>> byCase = new HashMap<>();
    for (ActionEntry entry : actionReader.findByTargetsIn(roomIds, targets)) {
      ActionTarget target = entry.target();
      if (target == null) {
        continue;
      }
      UUID caseId =
          switch (target.kind()) {
            case REPAIR_CASE -> target.id();
            case CAUSE_NOTE, PROGRESS_NOTE, CORRECTION_REQUEST -> caseOfNote.get(target.id());
            default -> null;
          };
      if (caseId != null) {
        byCase.computeIfAbsent(caseId, id -> new ArrayList<>()).add(entry);
      }
    }
    return byCase;
  }

  private List<RepairCase> afterCursor(
      UUID roomRecordId, PartySide viewer, Instant hiddenAfter, String cursor, Limit limit) {
    RepairCase last =
        cases
            .findByIdAndRoomRecordId(parseCursor(cursor), roomRecordId)
            // 목록 쿼리와 같은 숨김: 보는 사람에게 보이지 않는 건이면 없는 커서와 같게 거절한다(#289 리뷰)
            .filter(
                row -> row.getCreatedBySide() == viewer || !row.getCreatedAt().isAfter(hiddenAfter))
            .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED));
    return cases.findVisibleAfter(
        roomRecordId, viewer, hiddenAfter, last.getCreatedAt(), last.getId(), limit);
  }

  /** 이 건의 행동 가운데 보는 사람에게 보이는 것({@code room_seq} 순 그대로). */
  private static List<ActionEntry> visibleHistory(
      Map<UUID, List<ActionEntry>> historyByCase, RepairCase row, RepairSight sight) {
    return historyByCase.getOrDefault(row.getId(), List.of()).stream()
        .filter(entry -> sight.sees(entry.actorSide(), entry.createdAt()))
        .toList();
  }

  /**
   * 보이는 행동으로 다시 계산한 이 건의 상태(공유를 그만둔 뒤 목록 줄과 {@link #openCounts}가 같이 쓴다). 고친 내용 맞아요(대상이 고친 내용)가 내용의
   * 새 판을 만들어서 함께 쌓는다(상세 visibleActions와 같음, #287·#289 리뷰).
   */
  private RepairState replay(RepairCase row, List<ActionEntry> visible) {
    return Replay.fold(
        rules,
        visible.stream()
            .filter(entry ->
                isRepairCaseTarget(entry, row.getId())
                    || entry.type() == ActionType.RESPOND_CORRECTION)
            .toList());
  }

  private static boolean isRepairCaseTarget(ActionEntry entry, UUID repairCaseId) {
    return entry.target() != null
        && entry.target().kind() == TargetKind.REPAIR_CASE
        && entry.target().id().equals(repairCaseId);
  }

  private static int currentNo(RepairCase row, Map<Integer, RepairContent> contentsOfCase) {
    if (contentsOfCase != null) {
      for (RepairContent content : contentsOfCase.values()) {
        if (content.getId().equals(row.getCurrentContentId())) {
          return content.getNo();
        }
      }
    }
    throw new IllegalStateException("지금 판이 없어요: " + row.getId());
  }

  private static PartySide counterpartOf(PartySide side) {
    return side == PartySide.TENANT ? PartySide.LANDLORD : PartySide.TENANT;
  }

  private static UUID parseCursor(String cursor) {
    try {
      return UUID.fromString(cursor);
    } catch (IllegalArgumentException e) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
  }
}
