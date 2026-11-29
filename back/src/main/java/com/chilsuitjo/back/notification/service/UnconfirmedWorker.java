package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.repository.UnconfirmedStateStore;
import com.chilsuitjo.back.notification.repository.UnconfirmedStateStore.UnconfirmedSkipped;
import com.chilsuitjo.back.notification.rule.RequestStatus;
import com.chilsuitjo.back.notification.rule.UnconfirmedKey;
import com.chilsuitjo.back.notification.rule.UnconfirmedTransitions;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

/**
 * 미확인 작업자(K-11, 06 NOTI-5, 03 1-1 "미확인"). 미확인 기한이 지난 기다림을 켠 종류만 하나씩 미확인으로 만든다({@code
 * MARK_UNCONFIRMED}, 서버 행동). 요청마다 호실을 잠그고 다시 본다({@link UnconfirmedStateStore#check}). 멱등 키는 요청 + 그
 * 미확인 기한이라({@link UnconfirmedKey}) 두 작업자가 함께 돌거나 다시 돌아도 기회당 한 번이다. 운영에서는 꺼져 있다({@code
 * app.wait.unconfirmed-worker.enabled}).
 */
@Service
public class UnconfirmedWorker {

  private static final Logger log = LoggerFactory.getLogger(UnconfirmedWorker.class);
  private static final Instant START_DUE = Instant.EPOCH;
  private static final UUID START_ID = new UUID(0L, 0L);

  private final ResponseRequestRepository requests;
  private final UnconfirmedStateStore store;
  private final ActionPipeline pipeline;
  private final Clock clock;

  public UnconfirmedWorker(
      ResponseRequestRepository requests,
      UnconfirmedStateStore store,
      ActionPipeline pipeline,
      Clock clock) {
    this.requests = requests;
    this.store = store;
    this.pipeline = pipeline;
    this.clock = clock;
  }

  /**
   * 지금 기한이 지난 후보를 모두 한 번씩 본다. 한 번에 {@code pageSize}개씩, 읽은 마지막 요청 뒤부터 이어 읽는다.
   *
   * @return 이번에 미확인으로 만든 요청 수
   */
  public int runOnce(int pageSize) {
    if (pageSize < 1) {
      throw new IllegalArgumentException("pageSize는 1 이상이어야 해요");
    }
    if (store.enabledKinds().isEmpty()) {
      return 0;
    }
    Instant now = clock.instant();
    Instant afterDue = START_DUE;
    UUID afterId = START_ID;
    int marked = 0;
    while (true) {
      List<ResponseRequest> page =
          requests.findUnconfirmedDue(
              RequestStatus.WAITING,
              now,
              store.enabledKinds(),
              afterDue,
              afterId,
              Limit.of(pageSize));
      for (ResponseRequest request : page) {
        try {
          if (mark(request.getRoomRecordId(), request.getId(), request.getUnconfirmedDueAt())) {
            marked++;
          }
        } catch (RuntimeException e) {
          log.error("미확인 처리 실패: request={}, error={}", request.getId(), e.getClass().getName());
        }
      }
      if (page.size() < pageSize) {
        return marked;
      }
      ResponseRequest last = page.getLast();
      afterDue = last.getUnconfirmedDueAt();
      afterId = last.getId();
    }
  }

  private boolean mark(UUID roomRecordId, UUID requestId, Instant dueAt) {
    try {
      pipeline.executeAll(
          ActionBatch.of(roomRecordId, Actor.server(), UnconfirmedKey.of(requestId, dueAt))
              .accessCheck(() -> store.check(roomRecordId, requestId, dueAt))
              .step(
                  ActionType.MARK_UNCONFIRMED,
                  done -> ActionTarget.of(TargetKind.RESPONSE_REQUEST, requestId),
                  store,
                  UnconfirmedTransitions.INSTANCE));
      return true;
    } catch (UnconfirmedSkipped skipped) {
      log.debug("미확인 건너뜀: request={}, reason={}", requestId, skipped.reason());
      return false;
    }
  }
}
