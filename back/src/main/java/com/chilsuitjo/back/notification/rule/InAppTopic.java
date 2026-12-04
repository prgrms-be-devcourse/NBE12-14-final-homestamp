package com.chilsuitjo.back.notification.rule;

/**
 * 알려 줌·서비스 안내의 주제(V16 {@code ck_in_app_topic}, #116). 주제가 종류와 범위(계정·호실)를 정한다. 이름은 받는 사람이 겪은 사건을
 * 과거형으로 쓰고, 문구는 08이 정한다. 주제를 더하면 새 V 파일로 CHECK도 다시 만든다.
 */
public enum InAppTopic {
  /**
   * 번호 인증 해제(03 L, 불변식 8): 다른 계정이 같은 번호를 인증해 이 계정의 번호 인증이 풀렸다. 계정 알림이라 호실·대상·요청 ID가 없고 묶지 않는다. 가입과
   * 같은 트랜잭션에 저장하고 실패하면 가입도 실패한다(#106).
   */
  PHONE_VERIFICATION_RELEASED(InAppKind.SERVICE, false),

  /**
   * 상대가 수리 건에 사진을 더했다(06 REP-7g, 08 "덧붙이기": 확인이 필요 없어 서비스 안 알림만). 호실 알림이고 대상은 그 수리 건이다. 사진 추가와 같은
   * 트랜잭션에 저장한다(#381).
   */
  REPAIR_PHOTO_ADDED(InAppKind.INFO, true),

  /**
   * 상대가 자기가 올린 사진에 "잘못 올린 사진" 표시를 붙였다(03 1-3 PHO-9, 08 "덧붙이기": 확인이 필요 없어 서비스 안 알림만). 호실 알림이고 대상은 그
   * 사진이다. 표시를 떼면 보내지 않는다. 표시 행동과 같은 트랜잭션에 저장한다(#485).
   */
  PHOTO_MARKED_WRONG(InAppKind.INFO, true),

  /**
   * 같이 확인된 지불의 합이 바뀌어 수리비 부담 안건이 움직였다(03 E "(자동) 지불 합계 변경", 06 MONEY-3b·3e): 합의가 풀렸거나 합이 맞지 않는 기다리던
   * 안이 "금액이 바뀌어 닫힘"으로 닫혔다. 누구의 차례도 아니라 응답 요청·문자 없이 알려 줌만 두 사람에게 간다(#484 D 리뷰). 호실 알림이고 대상은 그 수리
   * 건이다. {@code PaymentAmountConfirmed}를 낸 행동(지불 확인)과 같은 트랜잭션에 저장하고, 저장이 실패하면 그 행동도 함께 되돌아간다(#224).
   */
  REPAIR_TOTAL_CHANGED(InAppKind.INFO, true),

  /**
   * 초대받은 사람이 링크에서 문자 그만 받기를 눌러 초대 번호가 비었다(06 NOTI-8a, 03 K "상대가 문자를 그만 받기로 했어요", #83). 그 링크를 발급한
   * 회원에게 가는 호실 알림이고 대상 기록은 없다. 번호를 비운 그만 받기({@code CLEARED})와 같은 트랜잭션에 저장한다. 거절된 자리·초대한 측 탈퇴({@code
   * CLEARED_QUIET})와 번호를 비우지 않은 경우에는 만들지 않는다(V24).
   */
  COUNTERPART_OPTED_OUT(InAppKind.INFO, true),

  /**
   * 내가 보낸 확인 요청에 상대가 답하지 않아 미확인이 됐다(03 1-1 "미확인", K-11). 호실 알림이고 대상은 그 요청의 대상이다. 미확인 처리({@code
   * MARK_UNCONFIRMED})와 같은 트랜잭션에 저장한다(V26).
   */
  REQUEST_UNCONFIRMED(InAppKind.INFO, true),

  /**
   * 보낸 사람 계정의 하루 문자 한도에 닿아 문자를 내일 아침으로 미뤘다(03 K "한도", 06 NOTI-9b "오늘 보낼 수 있는 문자를 다 써서 내일 아침에 보내요").
   * 그 회원에게 가는 계정 알림이고 하루에 한 번이다. 어느 호실·누구에게 가는 문자인지는 담지 않는다(V27).
   */
  SMS_DAILY_LIMIT_REACHED(InAppKind.SERVICE, false),

  /**
   * 상대가 자기가 올린 사진을 개인정보 때문에 지웠다(03 6-1 PHO-5, 08 "덧붙이기": 확인이 필요 없어 서비스 안 알림만). 호실 알림이고 대상은 없다(하루치
   * 여러 장을 한 줄로 묶어서, 누르면 그 호실로 간다). 같은 날({@code app.zone}) 같은 호실이면 새 줄 없이 개수만 늘린다(NOTI-7b). 지우기 행동과
   * 같은 트랜잭션에 저장한다(#485).
   */
  PHOTO_ERASED(InAppKind.INFO, true, true),

  /**
   * 처리방침 새 판이 나왔다(06 CONS-4c, 03 6-2 "처리방침은 알리기만 한다"). 계정 알림이라 호실·대상·요청 ID가 없고 묶지 않는다. 원인 행동이 서비스
   * 안에 없어(판은 배포로 바뀜) 로그인·재발급이 커밋된 뒤 따로 연 트랜잭션에서 "알린 판 기록"과 함께 저장한다. 실패하면 그 둘만 되돌아가고 인증은
   * 성공한다(decisions 2026-11-29, #332, V29).
   */
  PRIVACY_POLICY_CHANGED(InAppKind.SERVICE, false),

  /**
   * 함께 쓰던 상대가 탈퇴했다(03 6-4 "상대가 탈퇴한 뒤 남은 사람", 06 KEEP-4b). 그 호실에 연결된 남은 회원에게 가는 호실 알림이고 대상 기록은 없다.
   * 닫힌 요청 건수·이름은 담지 않는다(#116, #370 Q11, #601 A 답). 탈퇴 저장과 같은 트랜잭션에 저장한다({@code
   * CounterpartWithdrawalNotices}, V30).
   */
  COUNTERPART_WITHDRAWN(InAppKind.INFO, true),

  /**
   * 초대받은 사람이 연결했다(03 1-4 "연결하는 순간", 06 LINK-1g). 초대한 쪽에 가는 호실 알림이고 대상 기록은 없다. 이름은 담지 않는다(#116). 연결
   * 저장과 같은 트랜잭션에 저장한다({@code ConnectionFollowUp}, V31).
   */
  COUNTERPART_CONNECTED(InAppKind.INFO, true),

  /**
   * 이 계정의 비밀번호가 바뀌었다(06 ACC-4a 변경·ACC-5b 재설정, 03 L). 내가 하지 않은 변경을 알아채게 하는 계정 알림이라 호실·대상·요청 ID가 없고
   * 묶지 않는다. 원인 행동이 서비스 안에 있어 변경·재설정과 같은 트랜잭션에 저장하고, 실패하면 변경도 되돌아간다(#606). 문자는 D의 계정 보안 문자 발송기
   * 몫이다(#261, V32).
   */
  PASSWORD_CHANGED(InAppKind.SERVICE, false),

  /**
   * 사진 속 다른 사람이 권리 요청 창구로 내가 올린 사진을 지워 달라고 했다(06 PHO-7, 03 6-1 "다른 사람의 정보"). 올린 측에게만 가는 호실 알림이고 대상은
   * 그 사진이다(누르면 사진으로 가서 [사진 파일만 지우기]). 운영 명령({@code --photo-third-party-request})이 따로 연 트랜잭션에서
   * 저장한다(V41, #691).
   */
  PHOTO_ERASE_REQUESTED(InAppKind.INFO, true),

  /**
   * 기한({@code photo.third-party.deadline}) 안에 지우지 않아 운영 명령이 내가 올린 사진의 파일을 지웠다(06 PHO-7a). 올린 측에게만
   * 가는 호실 알림이고 대상은 그 사진이다. 지우기 행동({@code ERASE_PHOTO}, {@code ops:<담당>})과 같은 트랜잭션에 저장한다(V41, #691).
   */
  PHOTO_ERASED_ON_REQUEST(InAppKind.INFO, true),

  /**
   * 정산 자동 마감 예고(06 KEEP-2b, 03 A "(자동) 정산 자동 마감", #537): 거주 종료 뒤 자동 마감 기한 30일·7일 전에 양쪽 당사자에게 한 번씩
   * 간다(공유를 그만둔 사람에게도, 탈퇴한 사람은 빼고). 서비스 안내라 문자는 없고 대상 기록도 없는 호실 알림이다. 같은 호실·같은 차례는 한 줄만 두도록 {@link
   * com.chilsuitjo.back.notification.service.InAppNotifier#notifyOnce}로 저장한다. 자동 마감 작업자가 호실을 잠근
   * 트랜잭션에서 저장한다(V44).
   */
  AUTOCLOSE_SOON(InAppKind.SERVICE, true),

  /**
   * 내가 이 호실 기록 공유를 그만뒀다(03 B "공유 그만두기" 결과 알림, 6-2 "누른 직후 알림함에 결과", 06 CONS-3). 그만둔 회원에게 가는 호실 알림이고
   * 대상 기록은 없다. 건수는 담지 않고(#116, #314 7308035785 1번) 화면이 알림 시각(= 그만둔 시각)을 기간으로 보여 준다. 그만두기 저장과 같은
   * 트랜잭션에 저장한다({@code SharingNotices}, V46).
   */
  SHARING_STOPPED(InAppKind.INFO, true),

  /**
   * 함께 쓰던 상대가 이 호실 기록 공유를 그만뒀다(03 B·6-2 "상대 알림"). 그 호실에 연결된 상대 회원(공유를 그만둔 회원 포함)에게 가는 호실 알림이고
   * 대상·이름은 없다(#116). 그만두기 저장과 같은 트랜잭션에 저장한다({@code SharingNotices}, V46).
   */
  COUNTERPART_SHARING_STOPPED(InAppKind.INFO, true),

  /**
   * 상대가 이 호실 기록을 다시 공유했다(03 B "다시 공유하기": 상대에게 하루 묶음). 연결된 상대 회원에게 가는 호실 알림이고 대상·이름은 없다. 같은 날 같은
   * 호실이면 개수만 늘린다({@code PHOTO_ERASED}와 같은 방식, 키는 받는 회원별). 다시 공유 저장과 같은 트랜잭션에 저장한다({@code
   * SharingNotices}, V46).
   */
  COUNTERPART_SHARING_RESUMED(InAppKind.INFO, true, true),

  /**
   * 함께 쓰던 상대가 탈퇴했고, 내가 공유를 그만둔 동안 상대가 남긴 기록이 이제 보인다(03 6-4 "상대가 탈퇴한 뒤 남은 사람", #370 Q11, decisions
   * 2026-11-30 #314 선행 계약 4). {@link #COUNTERPART_WITHDRAWN} 대신 남기며 화면은 탈퇴 문구 뒤에 "공유를 그만뒀던 동안 남긴
   * 기록도 이제 보여요"를 붙인다. 건수·이름은 없다. 고르는 쪽은 room이다({@code CounterpartWithdrawalNotices}의 {@code
   * revealed}, V46).
   */
  COUNTERPART_WITHDRAWN_REVEALED(InAppKind.INFO, true),

  /**
   * 거주 종료 안내(03 A 204 "(자동) 거주 종료 안내", 08 부록 "거주 종료 안내", #821). 거주 종료가 되는 트랜잭션에서 그 호실에 연결된 양쪽
   * 회원(공유를 그만둔 회원 포함, 탈퇴·연결 전 자리는 빼고)에게 한 번 남기는 호실 알림이고 대상 기록은 없다. 서비스 안내라 문자는 없다. 문장은 저장하지 않고 알림
   * 목록이 자동 마감 예정일·내가 요청했다가 거주 종료로 닫힌 확인 요청 수를 채워 준다({@code RoomEndNotices}).
   */
  RESIDENCE_ENDED(InAppKind.SERVICE, true),

  /*
   * 상대의 답·상태 변경 알려 줌(03 K "알려 줌: 열람·확인·이견, 상태 변경", 03 D·E 표에서 문자 칸이 "- (서비스 안 알림)"인 행동, #G1).
   * 모두 행동한 측의 상대(연결된 회원) 한 사람에게 가는 호실 알림이고 대상은 그 수리 건이다(누르면 수리 상세의 지금 사유). 어느 쪽이든 공유 중단
   * 제한이 살아 있으면 만들지 않는다(사진 추가 알림과 같은 조건, 불변식 18). 사유 글은 담지 않는다(#116). 원인 행동과 같은 트랜잭션에 저장한다.
   * 이 줄들은 V48이 CHECK에 더한다.
   */

  /** 상대가 내가 등록한 하자에 [맞아요]로 답했다(03 D 334, {@code RESPOND_DEFECT} ACK). */
  DEFECT_CONFIRMED(InAppKind.INFO, true),

  /** 상대가 내가 등록한 하자에 [더 필요해요](보류)로 답했다(03 D 335, {@code RESPOND_DEFECT} NEED_MORE). 다음 할 일은 보충이다. */
  DEFECT_MORE_REQUESTED(InAppKind.INFO, true),

  /** 상대가 내가 등록한 하자에 [사실과 달라요](이견)로 답했다(03 D 335, {@code RESPOND_DEFECT} DISPUTE). */
  DEFECT_DISPUTED(InAppKind.INFO, true),

  /** 상대가 수리를 시작했다(03 D 366, {@code START_REPAIR}). 요청 없는 상태 변경이다. */
  REPAIR_STARTED(InAppKind.INFO, true),

  /**
   * 상대가 [아직 안 됐어요]를 남겼다(03 D 372 종료 확인 대기에서, 376 혼자 종료 뒤 이견, 같은 {@code NOT_YET}). 받는 사람은 종료를 요청했거나
   * 혼자 종료한 측이다.
   */
  REPAIR_NOT_DONE(InAppKind.INFO, true),

  /**
   * 상대가 종료를 확인했다(03 D 종료 확인·늦게 종료 확인, {@code CONFIRM_CLOSE}). 받는 사람은 종료를 요청했거나 혼자 종료한 측이다. 아직 안
   * 됐어요와 짝이라 확인 요청의 답이 긍정이든 부정이든 요청한 측이 안다(사용자 결정 2026-12-03). 같은 요청에 하자 맞아요도 남으면 {@link
   * #DEFECT_CONFIRMED}가 따로 한 줄 더 간다.
   */
  REPAIR_CLOSE_CONFIRMED(InAppKind.INFO, true),

  /** 상대가 내 원인 설명에 답했다(03 D 388 "응답 필요가 아니라서 서비스 안 알림만", {@code RESPOND_CAUSE}). 대상은 상위 수리 건이다. */
  CAUSE_NOTE_ANSWERED(InAppKind.INFO, true),

  /**
   * 상대가 내 수리비 나누기 안에 이견을 남겼다(03 E 433, {@code DISPUTE_PROPOSAL}, 안건이 수리비 부담일 때만). 대상은 그 수리 건이다.
   * 역제안은 응답 필요라 여기 들지 않는다.
   */
  REPAIR_COST_DISPUTED(InAppKind.INFO, true);

  private final InAppKind kind;
  private final boolean roomScoped;
  private final boolean dailyDigest;

  InAppTopic(InAppKind kind, boolean roomScoped) {
    this(kind, roomScoped, false);
  }

  InAppTopic(InAppKind kind, boolean roomScoped, boolean dailyDigest) {
    if (dailyDigest && !roomScoped) {
      throw new IllegalArgumentException("하루 묶음은 호실 알림만 돼요");
    }
    this.kind = kind;
    this.roomScoped = roomScoped;
    this.dailyDigest = dailyDigest;
  }

  public InAppKind kind() {
    return kind;
  }

  /** 호실 알림이면 true(호실 필수), 계정 알림이면 false(호실·대상 없음). */
  public boolean roomScoped() {
    return roomScoped;
  }

  /**
   * 같은 날 같은 호실의 알림을 한 줄로 묶나({@code group_key}·{@code group_count}, NOTI-7b). 호실 주제만 된다. 키는 {@code
   * JpaInAppNotifier}가 만든다.
   */
  public boolean dailyDigest() {
    return dailyDigest;
  }
}
