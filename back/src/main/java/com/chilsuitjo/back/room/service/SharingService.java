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
import com.chilsuitjo.back.room.dto.SharingChanged;
import com.chilsuitjo.back.room.entity.Party;
import com.chilsuitjo.back.room.repository.PartyRepository;
import com.chilsuitjo.back.room.repository.PartyStateStore;
import com.chilsuitjo.back.room.rule.ConsentVersion;
import com.chilsuitjo.back.room.rule.PartyState;
import com.chilsuitjo.back.room.rule.PartyStatus;
import com.chilsuitjo.back.room.rule.PartyTransitions;
import com.chilsuitjo.back.room.rule.ResumePreview;
import com.chilsuitjo.back.room.rule.RoomStatus;
import com.chilsuitjo.back.room.rule.ShareReconsent;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공유 그만두기·다시 공유하기(06 CONS-3, 03 B). 상태를 바꾸는 두 요청의 트랜잭션은 pipeline이 연다(09 3-1). 그래서 그 둘에는 {@code
 * Transactional}을 두지 않는다. 다시 공유 미리보기는 읽기만 한다.
 *
 * <p>HTTP 입구는 {@code SharingController}({@code POST /api/rooms/{id}/stop-sharing}·{@code
 * resume-sharing}, {@code GET .../resume-sharing/preview})이고, 버튼은 호실 상세 {@code availableActions}의
 * {@code stop-sharing}·{@code resume-sharing}이다. 저장 경로는 {@link PartyStateStore#stopping}·{@link
 * PartyStateStore#resuming}이다. 이 입구는 #314의 CONS-3 병합 조건(돈 쪽 #471, K-11 등)이 모두 채워진 PR에서만 dev에 들어간다.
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
  private final SharingEntry entry;

  /** 공유 그만두기. 같은 키로 다시 오면 처음 행동을 그대로 두고 지금 자리 상태를 돌려준다(pipeline 멱등). */
  public SharingChanged.Result stop(UUID roomRecordId, UUID memberId, String idempotencyKey) {
    entry.require(ActionType.STOP_SHARING, null);
    BatchResult result =
        pipeline.executeAll(
            ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
                .step(ActionType.STOP_SHARING, done -> null, store.stopping(), rules));
    return changed(roomRecordId, memberId, result);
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
    entry.require(ActionType.RESUME_SHARING, room.myStatus());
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
  public SharingChanged.Result resume(
      UUID roomRecordId,
      UUID memberId,
      String idempotencyKey,
      String consentVersion,
      Integer seenRecordCount) {
    entry.require(ActionType.RESUME_SHARING, access.require(roomRecordId, memberId).myStatus());
    String version = ConsentVersion.require(consentVersion);
    if (seenRecordCount == null || seenRecordCount < 0) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED);
    }
    BatchResult result =
        pipeline.executeAll(
            ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
                .firstRunCheck(() -> termsVersions.requireCurrentShareConsent(version))
                .step(
                    ActionType.RESUME_SHARING, done -> null, store.resuming(seenRecordCount), rules)
                .record(ActionType.SHARE_CONSENT, Map.of("consentVersion", version)));
    return changed(roomRecordId, memberId, result);
  }

  /**
   * 바뀐 문구로 다시 동의하기(03 6-2, CONS-2c, {@code POST /api/rooms/{id}/share-consent}). {@code
   * SHARE_CONSENT} 한 줄(payload {@code consentVersion})만 남긴다. 상태 칸이 없는 행동이라 정산 완료 호실에서도 다른 기록 쓰기를 열지
   * 않는다.
   *
   * <p>판이 없으면 {@code CONSENT_REQUIRED}(여기서 먼저). 처음 실행에서만(같은 키의 재생은 처음 결과) 호실을 잠근 뒤 본다: 지금 판이 아니면
   * {@code VERSION_CONFLICT}(옛 판을 지금 판 동의로 보지 않는다), 다시 동의할 사람이 아니면({@link ShareReconsent#needed},
   * 이미 지금 판이거나 공유 중이 아님) {@code INVALID_STATE}다. 잠근 뒤 보므로 다른 키로 동시에 와도 한 줄만 남는다.
   */
  public SharingChanged.Result reconsent(
      UUID roomRecordId, UUID memberId, String idempotencyKey, String consentVersion) {
    access.require(roomRecordId, memberId);
    String version = ConsentVersion.require(consentVersion);
    BatchResult result =
        pipeline.executeAll(
            ActionBatch.of(roomRecordId, Actor.member(memberId), idempotencyKey)
                .firstRunCheck(() -> {
                  termsVersions.requireCurrentShareConsent(version);
                  requireReconsent(roomRecordId, memberId);
                })
                .record(ActionType.SHARE_CONSENT, Map.of("consentVersion", version)));
    return changed(roomRecordId, memberId, result);
  }

  /** 지금 다시 동의할 사람인가. 호실 상세의 {@code reconsent-sharing}과 같은 판단이다. */
  public boolean reconsentNeeded(UUID roomRecordId, UUID memberId, PartyStatus myStatus) {
    return ShareReconsent.needed(
        myStatus,
        actions.findByMember(memberId, List.of(roomRecordId), Set.of(ActionType.SHARE_CONSENT)),
        termsVersions.shareConsent());
  }

  private void requireReconsent(UUID roomRecordId, UUID memberId) {
    if (!reconsentNeeded(
        roomRecordId, memberId, access.require(roomRecordId, memberId).myStatus())) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
  }

  /** 저장이 커밋된 뒤 내 자리를 다시 읽어 결과를 만든다(거주 종료 결과와 같은 방식). 같은 키로 다시 온 요청이면 그사이 바뀐 상태일 수 있다. */
  private SharingChanged.Result changed(UUID roomRecordId, UUID memberId, BatchResult result) {
    RoomAccess room = access.require(roomRecordId, memberId);
    Party mine =
        parties
            .findById(room.partyId())
            .orElseThrow(() -> new IllegalStateException("확인한 자리가 없어요: " + room.partyId()));
    return new SharingChanged.Result(
        new SharingChanged(roomRecordId, mine.getStatus(), mine.getSharingStoppedAt()),
        result.replayed());
  }
}
