package com.chilsuitjo.back.notification.dto;

import java.util.UUID;

/**
 * 회원 문자 링크({@code /r/{noticeId}})를 연 결과(06 4-1 {@code POST /api/me/notices/{id}/open}, NOTI-3c,
 * #533). 화면은 이 값으로만 기록 상세 주소를 만든다(돌아올 주소에서 상세 경로를 받지 않음).
 *
 * @param roomRecordId 그 통지의 호실
 * @param target 그 통지가 걸린 응답 요청의 대상
 */
public record NoticeOpened(UUID roomRecordId, RequestTarget target) {}
