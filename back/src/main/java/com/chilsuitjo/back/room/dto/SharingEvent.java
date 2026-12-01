package com.chilsuitjo.back.room.dto;

import com.chilsuitjo.back.action.rule.ActionType;
import java.time.Instant;

/**
 * 공유 내역의 행동 한 줄(06 4-2 {@code GET /api/me/sharing}). 다시 공유하기는 한 요청에 {@code RESUME_SHARING}과 {@code
 * SHARE_CONSENT}가 같은 시각으로 함께 남는다(06 4장 ⑤).
 *
 * @param type {@code SHARE_CONSENT}·{@code STOP_SHARING}·{@code RESUME_SHARING}
 * @param at 행동 시각
 * @param consentVersion 공유 동의 문구 판. {@code SHARE_CONSENT}에만 있고 나머지는 null
 */
public record SharingEvent(ActionType type, Instant at, String consentVersion) {}
