package com.chilsuitjo.back.room.dto;

/**
 * 바뀐 문구로 기록 공유 다시 동의하기 요청(06 4-3 {@code POST /api/rooms/{id}/share-consent}, CONS-2c).
 *
 * @param consentVersion 화면이 보여 준 공유 동의 문구 판(06 CONS-2). 없으면 {@code CONSENT_REQUIRED}, 지금 판이 아니면
 *     {@code VERSION_CONFLICT}
 */
public record ShareConsentRequest(String consentVersion) {}
