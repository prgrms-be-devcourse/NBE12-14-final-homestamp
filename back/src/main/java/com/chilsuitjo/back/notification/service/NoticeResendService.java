package com.chilsuitjo.back.notification.service;

import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.ActionStep;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.BatchResult;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.dto.NoticeResendResult;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.entity.Notice;
import com.chilsuitjo.back.notification.entity.ResponseRequest;
import com.chilsuitjo.back.notification.repository.NoticeRepository;
import com.chilsuitjo.back.notification.repository.NoticeResendStateStore;
import com.chilsuitjo.back.notification.repository.ResponseRequestRepository;
import com.chilsuitjo.back.notification.rule.NoticeResendTransitions;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 최종 실패한 문자 통지 다시 보내기(06 NOTI-6b, 4-9 {@code POST /api/notices/{id}/resend}, 03 1-1·K). 보낸 측(그 요청을
 * 만든 측의 회원)만 한다. 다른 사람·없는 통지·응답 요청이 없는 통지는 모두 {@code NOT_FOUND}라 통지가 있는지 드러내지 않는다.
 *
 * <p>행동은 {@code RESEND_NOTICE}(대상 = 원래 통지, payload {@code resentNoticeId})이고 같은 트랜잭션에서 새 통지와 문자 줄을
 * 넣는다. 호실 단계(정산 완료·합류 전·내가 공유를 그만둠)는 pipeline이 막는다. 같은 키로 다시 오면 처음 결과를 돌려주고, 다른 키로 또 누르면 {@code
 * RESEND_USED}다(동시에 눌러도 호실 잠금과 V25 유니크가 하나만 남긴다).
 */
@Service
public class NoticeResendService {

  private final NoticeRepository notices;
  private final ResponseRequestRepository requests;
  private final CounterpartReader counterparts;
  private final ActionPipeline pipeline;
  private final NoticeResendStateStore store;

  public NoticeResendService(
      NoticeRepository notices,
      ResponseRequestRepository requests,
      CounterpartReader counterparts,
      ActionPipeline pipeline,
      NoticeResendStateStore store) {
    this.notices = notices;
    this.requests = requests;
    this.counterparts = counterparts;
    this.pipeline = pipeline;
    this.store = store;
  }

  public NoticeResendResult resend(UUID noticeId, UUID memberId, String idempotencyKey) {
    // 호실을 먼저 잠그려고 잠그기 전에 읽는다(호실 → 통지 → 요청). 통지의 호실·요청은 만든 뒤 바뀌지 않는다
    UUID roomRecordId =
        notices
            .findRequestRoomId(noticeId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    BatchResult result =
        pipeline.executeAll(
            ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
                .accessCheck(() -> requireSender(noticeId, roomRecordId, memberId))
                .step(
                    ActionStep.of(
                        ActionType.RESEND_NOTICE,
                        done -> ActionTarget.of(TargetKind.NOTICE, noticeId),
                        store,
                        NoticeResendTransitions.INSTANCE)));
    Notice resent = notices.findByResendOfNoticeId(noticeId).orElseThrow();
    return new NoticeResendResult(resent.getId(), result.replayed());
  }

  /** 호실을 잠근 뒤 통지를 잠그고, 이 회원이 그 요청을 보낸 측인지 본다. 아니면 통지가 있는지 드러내지 않는다. */
  private void requireSender(UUID noticeId, UUID roomRecordId, UUID memberId) {
    Notice notice =
        notices
            .findForUpdate(noticeId)
            .filter(n -> n.getRoomRecordId().equals(roomRecordId))
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    ResponseRequest request = requests.findById(notice.getResponseRequestId()).orElseThrow();
    PartyFacts sender = counterparts.read(roomRecordId, request.getRequestedBySide()).mine();
    if (sender == null || !memberId.equals(sender.memberId())) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
  }
}
