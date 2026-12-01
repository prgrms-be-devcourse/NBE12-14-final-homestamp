package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.BatchResult;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.member.service.TermsVersions;
import com.chilsuitjo.back.room.repository.PartyStateStore;
import com.chilsuitjo.back.room.rule.ConsentVersion;
import com.chilsuitjo.back.room.rule.PartyTransitions;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 공유 그만두기·다시 공유하기(06 CONS-3, 03 B). 트랜잭션은 pipeline이 연다(09 3-1). 그래서 여기에 {@code @Transactional}을 두지
 * 않는다.
 *
 * <p><b>아직 켜지 않는다</b>: 이 서비스를 부르는 HTTP 입구({@code POST /api/rooms/{id}/stop-sharing}·{@code
 * resume-sharing})가 없다. #314의 CONS-3 병합 조건(돈 쪽 #471, K-11, 다시 공유 때 요청 열기 CONS-3m, 행동 시각 순서 검증 등)이
 * 모두 채워진 PR에서 입구를 연다. 지금은 저장 경로({@link PartyStateStore#stopping}·{@link PartyStateStore#resuming})를
 * 실제 DB로 시험하는 데만 쓴다.
 *
 * <p>오류: 남의 호실 {@code NOT_FOUND}, 정산 완료 {@code SETTLED}·합류 전 기록 {@code JOINED_RECORD}·이미 그만둠 {@code
 * SHARING_STOPPED}는 pipeline이(다시 공유는 정산 완료 뒤·그만둔 상태에서도 됨, CONS-3i), 내 자리 상태가 맞지 않으면 {@code
 * INVALID_STATE}는 규칙이 낸다.
 */
@Service
@RequiredArgsConstructor
public class SharingService {

  private final ActionPipeline pipeline;
  private final PartyStateStore store;
  private final PartyTransitions rules;
  private final TermsVersions termsVersions;

  /** 공유 그만두기. 같은 키로 다시 오면 처음 결과를 돌려준다(pipeline 멱등). */
  public BatchResult stop(UUID roomRecordId, UUID memberId, String idempotencyKey) {
    return pipeline.executeAll(
        ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
            .step(ActionType.STOP_SHARING, done -> null, store.stopping(), rules));
  }

  /**
   * 다시 공유하기. 한 요청에 {@code RESUME_SHARING}과 {@code SHARE_CONSENT}(payload {@code consentVersion})를
   * 남긴다 (06 4장 ⑤ "RESUME_SHARING, SHARE_CONSENT"). 판이 없으면 {@code CONSENT_REQUIRED}(여기서 먼저), 지금 판이
   * 아니면 처음 실행에서만 {@code VERSION_CONFLICT}다(연결과 같음, #332). 미리보기에서 본 기록 수 비교(CONS-3h)는 아직 없다.
   */
  public BatchResult resume(
      UUID roomRecordId, UUID memberId, String idempotencyKey, String consentVersion) {
    String version = ConsentVersion.require(consentVersion);
    return pipeline.executeAll(
        ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
            .firstRunCheck(() -> termsVersions.requireCurrentShareConsent(version))
            .step(ActionType.RESUME_SHARING, done -> null, store.resuming(), rules)
            .record(ActionType.SHARE_CONSENT, Map.of("consentVersion", version)));
  }
}
