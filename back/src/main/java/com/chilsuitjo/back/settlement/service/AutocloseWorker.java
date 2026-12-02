package com.chilsuitjo.back.settlement.service;

import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InAppNotifier;
import com.chilsuitjo.back.room.dto.AutocloseDue;
import com.chilsuitjo.back.room.service.RoomQueryService;
import com.chilsuitjo.back.settlement.repository.SettlementStateStore.AutocloseSkipped;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 정산 자동 마감 작업자(06 KEEP-2, 03 A "(자동) 정산 자동 마감", #537). 거주 종료(정산 완료 전) 호실을 자동 마감 기한 순으로 보고, 기한이 지났으면
 * 마감하고 30일·7일 안이면 예고 알림을 보낸다. 호실마다 따로 트랜잭션이라 한 호실이 실패해도 다음 호실은 이어 가고, 실패한 호실은 다음 차례에 다시 본다.
 *
 * <p><b>마감</b>: 서버 행동 {@code AUTOCLOSE}를 pipeline으로 남긴다({@link SettlementService#autocloseStep()},
 * #770 A 7330831616). 키는 {@code autoclose:<호실 ID>} 하나라 두 작업자가 함께 돌거나 다시 돌아도 행동은 한 번이다. 호실을 잠근 뒤 아직
 * 거주 종료이고 기한이 지났는지 다시 보고(사람이 먼저 정산을 끝냈으면 건너뜀), 그사이 정산이 끝났으면 정산 쪽이 {@link AutocloseSkipped}로 건너뛴다.
 * 서버 행동이라 공유 중단 중에도 마감한다(KEEP-2a).
 *
 * <p><b>예고</b>(KEEP-2b): 기한 30일 전부터 7일 전까지는 30일 차례, 7일 전부터 기한까지는 7일 차례다. 지금 차례 하나만 보내므로, 작업자가 처음 돌
 * 때 이미 지난 차례는 건너뛴다. 호실을 잠그고 아직 거주 종료인지 본 뒤 양쪽 당사자 회원에게 보낸다(공유를 그만둔 사람에게도, 탈퇴·연결 전 자리는 빼고). 같은 호실·같은
 * 차례는 회원마다 한 줄({@link InAppNotifier#notifyOnce}, 키 {@code AUTOCLOSE_SOON:<호실>:<30|7>}). 서비스 안내라 문자는
 * 없다.
 */
@Service
public class AutocloseWorker {

  private static final Logger log = LoggerFactory.getLogger(AutocloseWorker.class);
  private static final Instant START_DUE = Instant.EPOCH;
  private static final UUID START_ID = new UUID(0L, 0L);

  /** 예고 차례(03 A "마감 30일·7일 전 알림"). */
  enum NoticeStage {
    DAYS_30(Duration.ofDays(30)),
    DAYS_7(Duration.ofDays(7));

    private final Duration before;

    NoticeStage(Duration before) {
      this.before = before;
    }

    /** 기한 {@code dueAt}에 대해 {@code now}의 차례. 기한이 지났거나(마감할 때) 30일 전보다 이르면 빈 값. */
    static Optional<NoticeStage> at(Instant dueAt, Instant now) {
      if (!now.isBefore(dueAt)) {
        return Optional.empty();
      }
      if (!now.isBefore(dueAt.minus(DAYS_7.before))) {
        return Optional.of(DAYS_7);
      }
      if (!now.isBefore(dueAt.minus(DAYS_30.before))) {
        return Optional.of(DAYS_30);
      }
      return Optional.empty();
    }

    /** 한 번만 키. 예: {@code AUTOCLOSE_SOON:<호실 ID>:30}. */
    String onceKey(UUID roomRecordId) {
      return InAppTopic.AUTOCLOSE_SOON.name() + ":" + roomRecordId + ":" + before.toDays();
    }
  }

  /** 한 번 돈 결과. */
  public record RunResult(int closed, int noticed) {}

  private final RoomQueryService rooms;
  private final SettlementService settlements;
  private final ActionPipeline pipeline;
  private final RoomGateReader roomGates;
  private final CounterpartReader counterparts;
  private final InAppNotifier notifier;
  private final TransactionTemplate transactions;
  private final Clock clock;

  public AutocloseWorker(
      RoomQueryService rooms,
      SettlementService settlements,
      ActionPipeline pipeline,
      RoomGateReader roomGates,
      CounterpartReader counterparts,
      InAppNotifier notifier,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.notification.ttl:30d}") Duration noticeTtl) {
    // 한 번만 키는 알림 줄이 남아 있는 동안만 막는다. 줄이 30일 차례 창(23일)보다 먼저 만료되면 같은 예고가 다시 간다
    Duration longestWindow = NoticeStage.DAYS_30.before.minus(NoticeStage.DAYS_7.before);
    if (noticeTtl == null || noticeTtl.compareTo(longestWindow) < 0) {
      throw new IllegalArgumentException(
          "app.notification.ttl은 자동 마감 예고 차례 창(" + longestWindow.toDays() + "일) 이상이어야 해요");
    }
    this.rooms = rooms;
    this.settlements = settlements;
    this.pipeline = pipeline;
    this.roomGates = roomGates;
    this.counterparts = counterparts;
    this.notifier = notifier;
    this.transactions = new TransactionTemplate(transactionManager);
    this.clock = clock;
  }

  /**
   * 지금 기한이 지났거나 30일 안에 오는 호실을 모두 한 번씩 본다. 한 번에 {@code pageSize}개씩, 읽은 마지막 호실 뒤부터 이어 읽는다.
   *
   * @return 이번에 마감한 호실 수와 새로 남긴 예고 알림 수
   */
  public RunResult runOnce(int pageSize) {
    if (pageSize < 1) {
      throw new IllegalArgumentException("pageSize는 1 이상이어야 해요");
    }
    Instant now = clock.instant();
    Instant until = now.plus(NoticeStage.DAYS_30.before);
    Instant afterDue = START_DUE;
    UUID afterId = START_ID;
    int closed = 0;
    int noticed = 0;
    while (true) {
      List<AutocloseDue> page = rooms.autocloseDue(until, afterDue, afterId, pageSize);
      for (AutocloseDue room : page) {
        try {
          if (!room.dueAt().isAfter(now)) {
            if (close(room.roomRecordId())) {
              closed++;
            }
          } else {
            noticed += notice(room.roomRecordId());
          }
        } catch (RuntimeException e) {
          log.error("자동 마감 처리 실패: room={}, error={}", room.roomRecordId(), e.getClass().getName());
        }
      }
      if (page.size() < pageSize) {
        return new RunResult(closed, noticed);
      }
      AutocloseDue last = page.getLast();
      afterDue = last.dueAt();
      afterId = last.roomRecordId();
    }
  }

  /** 호실 하나를 마감한다. 잠근 뒤 아직 거주 종료이고 기한이 지났을 때만. 건너뛰면 false. */
  private boolean close(UUID roomRecordId) {
    try {
      pipeline.executeAll(
          ActionBatch.of(roomRecordId, Actor.server(), "autoclose:" + roomRecordId)
              .accessCheck(() -> requireDue(roomRecordId))
              .step(settlements.autocloseStep()));
      return true;
    } catch (NotDue | AutocloseSkipped skipped) {
      log.debug("자동 마감 건너뜀: room={}, reason={}", roomRecordId, skipped.getMessage());
      return false;
    }
  }

  /** pipeline이 호실을 잠근 뒤 부른다. 사람이 먼저 정산을 끝냈으면(거주 종료가 아님) 행동 없이 건너뛴다. */
  private void requireDue(UUID roomRecordId) {
    Instant now = clock.instant();
    if (rooms.autocloseDueAt(roomRecordId).filter(due -> !due.isAfter(now)).isEmpty()) {
      throw new NotDue();
    }
  }

  /** 호실 하나의 지금 차례 예고를 보낸다. 호실을 잠그고 다시 본다. 새로 남긴 알림 수. */
  private int notice(UUID roomRecordId) {
    Integer sent =
        transactions.execute(status -> {
          roomGates.lockAndRead(roomRecordId, Actor.server());
          Optional<NoticeStage> stage =
              rooms
                  .autocloseDueAt(roomRecordId)
                  .flatMap(due -> NoticeStage.at(due, clock.instant()));
          if (stage.isEmpty()) {
            return 0;
          }
          String onceKey = stage.get().onceKey(roomRecordId);
          RoomParties parties = counterparts.read(roomRecordId, PartySide.TENANT);
          int count = 0;
          for (PartyFacts party : List.of(parties.mine(), parties.counterpart())) {
            if (party.memberId() == null || party.withdrawn()) {
              continue;
            }
            InfoCommand command =
                InfoCommand.room(party.memberId(), roomRecordId, InAppTopic.AUTOCLOSE_SOON);
            if (notifier.notifyOnce(command, onceKey)) {
              count++;
            }
          }
          return count;
        });
    return sent == null ? 0 : sent;
  }

  /** 잠근 뒤 보니 마감할 때가 아님(이미 정산 완료 등). 행동 없이 되돌리고 건너뛴다. */
  private static final class NotDue extends RuntimeException {
    NotDue() {
      super("거주 종료가 아니거나 기한 전", null, false, false);
    }
  }
}
