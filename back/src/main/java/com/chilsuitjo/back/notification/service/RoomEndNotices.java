package com.chilsuitjo.back.notification.service;

import java.util.UUID;

/**
 * 거주 종료 안내(03 A 204 "(자동) 거주 종료 안내", 08 부록, #821). room의 거주 종료 저장({@code RoomEndStateStore})이 호실을
 * 거주 종료로 바꾸고 기다리던 요청을 닫은 뒤 같은 트랜잭션에서 한 번 부른다. 누구에게 남길지는 이 포트가 정한다.
 *
 * <p>받는 사람은 그 호실에 연결된 양쪽 회원이다. 공유를 그만둔 회원도 받고(08 671 "서비스 안내는 계속"), 탈퇴했거나 연결 전(번호만·초대됨·거절됨) 자리는 받지
 * 않는다. 문자는 없다. 같은 호실은 회원마다 한 줄이다({@code RESIDENCE_ENDED:<호실>}, {@link InAppNotifier#notifyOnce}).
 * 실패를 숨기지 않아 저장이 실패하면 거주 종료도 되돌아간다.
 */
public interface RoomEndNotices {

  /**
   * 거주 종료 안내를 남긴다.
   *
   * @param roomRecordId 방금 거주 종료가 된 호실
   * @return 새로 남긴 알림 수(0~2)
   */
  int residenceEnded(UUID roomRecordId);
}
