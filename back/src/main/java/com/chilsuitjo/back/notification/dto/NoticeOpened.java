package com.chilsuitjo.back.notification.dto;

import com.chilsuitjo.back.notification.rule.RequestKind;
import java.util.List;
import java.util.UUID;

/**
 * 회원 문자 링크({@code /r/{noticeId}})를 연 결과(06 4-1 {@code POST /api/me/notices/{id}/open}, NOTI-3c,
 * #533). 화면은 이 값으로만 기록 상세 주소를 만든다(돌아올 주소에서 상세 경로를 받지 않음).
 *
 * <p>화면이 갈 곳(A #678 7298780547): {@code batch}가 null이면 혼자 나간 문자라 {@code target} 상세로 간다. 목록이면 {@code
 * target}을 쓰지 않는다: 2건 이상은 "확인할 것 N건" 목록, 1건은 그 한 건의 대상 상세, 0건(묶음의 요청이 모두 닫힘)은 호실의 확인 카드로 간다.
 *
 * @param roomRecordId 그 통지의 호실
 * @param target 그 통지가 걸린 응답 요청의 대상(닫힌 요청일 수 있음)
 * @param batch 모은 문자(NOTI-1)를 이끈 통지면 그 문자에 담긴 요청 가운데 받는 사람이 나이고 아직 열린(기다림·미확인) 것. 혼자 나간 문자면 null
 */
public record NoticeOpened(UUID roomRecordId, RequestTarget target, List<BatchItem> batch) {

  /** 모은 문자에 담긴 열린 요청 하나와 그 종류·대상(화면이 내가 답할 것 카드를 종류·대상으로 찾음, 홈의 줄에는 요청 ID가 없음). */
  public record BatchItem(UUID requestId, RequestKind kind, RequestTarget target) {}
}
