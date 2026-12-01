package com.chilsuitjo.back.room.service;

import com.chilsuitjo.back.action.dto.ActionBatch;
import com.chilsuitjo.back.action.dto.Actor;
import com.chilsuitjo.back.action.dto.BatchResult;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.rule.RoomGateReader;
import com.chilsuitjo.back.action.service.ActionPipeline;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.member.service.TermsVersions;
import com.chilsuitjo.back.room.dto.ResumeSharingPreview;
import com.chilsuitjo.back.room.dto.RoomAccess;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.repository.PartyRepository;
import com.chilsuitjo.back.room.repository.PartyStateStore;
import com.chilsuitjo.back.room.rule.ConsentVersion;
import com.chilsuitjo.back.room.rule.PartyState;
import com.chilsuitjo.back.room.rule.PartyTransitions;
import com.chilsuitjo.back.room.rule.ResumePreview;
import com.chilsuitjo.back.room.rule.RoomStatus;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공유 그만두기·다시 공유하기(06 CONS-3, 03 B). 상태를 바꾸는 두 요청의 트랜잭션은 pipeline이 연다(09 3-1). 그래서 그 둘에는 {@code
 * Transactional}을 두지 않는다. 다시 공유 미리보기는 읽기만 한다.
 *
 * <p><b>아직 켜지 않는다</b>: 이 서비스를 부르는 HTTP 입구({@code POST /api/rooms/{id}/stop-sharing}·{@code
 * resume-sharing}, 미리보기 조회)가 없다. #314의 CONS-3 병합 조건(돈 쪽 #471, K-11, 다시 공유 때 요청 열기 CONS-3m, 행동 시각 순서
 * 검증 등)이 모두 채워진 PR에서 입구를 연다. 지금은 저장 경로({@link PartyStateStore#stopping}·{@link
 * PartyStateStore#resuming})와 미리보기를 실제 DB로 시험하는 데만 쓴다.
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
  private final RoomAccessService access;
  private final RoomGateReader gates;
  private final PartyRepository parties;
  private final ActionReader actions;

  /** 공유 그만두기. 같은 키로 다시 오면 처음 결과를 돌려준다(pipeline 멱등). */
  public BatchResult stop(UUID roomRecordId, UUID memberId, String idempotencyKey) {
    return pipeline.executeAll(
        ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
            .step(ActionType.STOP_SHARING, done -> null, store.stopping(), rules));
  }

  /**
   * 다시 공유 미리보기(06 CONS-3h, 03 6-2 "다시 공유할 때"). 잠그지 않고 행동을 남기지 않는다. 다시 공유할 수 없는 사람에게는 실제 다시 공유와 같은
   * 오류를 낸다: 당사자가 아니면 {@code NOT_FOUND}, 호실 단위 거절(합류 전 기록 {@code JOINED_RECORD})은 pipeline과 같은
   * {@code RoomGate}로, 자리 상태는 같은 {@link PartyTransitions#resumable}로 본다({@code INVALID_STATE}). 공유
   * 중단인데 그만둔 시각이 없으면 데이터 결함이라 다시 공유의 기록 비교와 같이 {@code IllegalStateException}이다({@link
   * Party#requireSharingStoppedAt}).
   */
  @Transactional(readOnly = true)
  public ResumeSharingPreview preview(UUID roomRecordId, UUID memberId) {
    RoomAccess room = access.require(roomRecordId, memberId);
    gates
        .read(roomRecordId, Actor.member(memberId))
        .rejection(ActionType.RESUME_SHARING)
        .ifPresent(code -> {
          throw new BusinessException(code);
        });
    PartyState now = PartyState.ofResuming(room.myStatus(), room.counterpartStatus(), null);
    if (!PartyTransitions.resumable(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    Party mine =
        parties
            .findById(room.partyId())
            .orElseThrow(() -> new IllegalStateException("확인한 자리가 없어요: " + room.partyId()));
    ResumePreview counts =
        ResumePreview.count(
            actions.findByRoom(roomRecordId), room.side(), mine.requireSharingStoppedAt());
    return ResumeSharingPreview.of(counts, room.roomStatus() == RoomStatus.SETTLED);
  }

  /**
   * 다시 공유하기. 한 요청에 {@code RESUME_SHARING}과 {@code SHARE_CONSENT}(payload {@code consentVersion})를
   * 남긴다 (06 4장 ⑤ "RESUME_SHARING, SHARE_CONSENT"). 판이 없으면 {@code CONSENT_REQUIRED}(여기서 먼저), 지금 판이
   * 아니면 처음 실행에서만 {@code VERSION_CONFLICT}다(연결과 같음, #332). 미리보기에서 본 기록 수가 없으면 {@code
   * VALIDATION_FAILED}(여기서 먼저), 잠근 뒤 다시 센 값과 다르면 {@code VERSION_CONFLICT}다(CONS-3h).
   *
   * @param seenRecordCount 미리보기의 {@link ResumeSharingPreview#recordCount}
   */
  public BatchResult resume(
      UUID roomRecordId,
      UUID memberId,
      String idempotencyKey,
      String consentVersion,
      Integer seenRecordCount) {
    String version = ConsentVersion.require(consentVersion);
    if (seenRecordCount == null || seenRecordCount < 0) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    return pipeline.executeAll(
        ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
            .firstRunCheck(() -> termsVersions.requireCurrentShareConsent(version))
            .step(ActionType.RESUME_SHARING, done -> null, store.resuming(seenRecordCount), rules)
            .record(ActionType.SHARE_CONSENT, Map.of("consentVersion", version)));
  }
}
