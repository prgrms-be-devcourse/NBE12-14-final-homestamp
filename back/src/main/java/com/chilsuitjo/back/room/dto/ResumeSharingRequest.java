package com.chilsuitjo.back.room.dto;

/**
 * 다시 공유하기 요청(06 4-3 {@code POST /api/rooms/{id}/resume-sharing}, CONS-3).
 *
 * @param consentVersion 기록 공유 동의 문구 판(06 CONS-2). 없으면 {@code CONSENT_REQUIRED}, 지금 판이 아니면 {@code
 *     VERSION_CONFLICT}
 * @param seenRecordCount 미리보기에서 본 {@code recordCount}(CONS-3h). 없으면 {@code VALIDATION_FAILED}, 잠근 뒤
 *     다시 센 값과 다르면 {@code VERSION_CONFLICT}
 */
public record ResumeSharingRequest(String consentVersion, Integer seenRecordCount) {}
