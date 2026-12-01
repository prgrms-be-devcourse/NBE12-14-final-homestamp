package com.chilsuitjo.back.notification.rule;

import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.dto.SoloCheck;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * 요청 없이 바로 혼자 진행할 수 있나(03 1-1 "혼자 진행 가능", 1-4 "이미 혼자 진행 가능한 건의 종료", #113 Q5). 03 1-1은 "판단은 기다림 타이머
 * 모듈의 함수 하나가 하고, 수리·점검·정산·거주 종료가 모두 이 함수를 부른다"라서 도메인이 아니라 여기에 둔다. 순수 함수다. {@code WaitService} 구현이
 * 호실을 잠근 뒤 {@code CounterpartReader}로 읽은 값을 넘긴다.
 *
 * <p>지금은 <b>상대 자리 사실로 확인할 수 있는 이유만</b> 연다. 근거나 시각을 확인할 수 없는 이유는 열지 않는다.
 *
 * <ul>
 *   <li>상대 없음({@code EMPTY}·{@code NUMBER_ONLY}): 연다, 성립 시각 없음. 번호만 있는 자리는 첫 초대 전이라 문자·링크가 나간 적이
 *       없고(03 B "상대 초대하기"), 초대됨에서 번호만으로 돌아가는 전이가 없다. 상대가 이 호실에서 행동한 적이 없다
 *   <li>상대 공유 중단: 연다, 성립 시각 = {@code sharing_stopped_at}. 다시 공유하면 풀리고 또 그만둘 수 있어 시각을 둔다. 상대가 탈퇴했으면
 *       보지 않는다({@link RoomParties#counterpartSharingStoppedApplies()}). 정산 끝내기·거주 종료 요청과 수리
 *       종료({@code CLOSE_CONFIRM})에는 쓰지 않는다(03 1-1 ④. 수리 종료는 물을 상대가 처음부터 없을 때만, #113 ③')
 *   <li>상대 탈퇴: 연다, 성립 시각 없음({@link SoloReason#COUNTERPART_WITHDRAWN}, 다섯 종류 모두). 03 6-4 "남은 사람은 혼자
 *       진행 가능(③)"이고, 수리 종료의 혼자 종료도 ③을 쓴다(03 1-1). 탈퇴는 그 회원의 토큰을 폐기하고 보낸 링크를 무효로 해(#432, #435) 상대가 이
 *       호실에서 다시 행동하지 않아 "그 뒤 상대 행동"을 볼 대상이 없다. {@code WITHDRAWN} 자리는 탈퇴(#432)가 만들 때만 생긴다
 *   <li>수신 거부({@code optedOut}: 링크에서 문자를 그만 받아 번호를 비운 초대됨 자리, #568): 연다, 성립 시각 없음({@link
 *       SoloReason#OPTED_OUT}, 03 1-1 ②, #83 7258751441). 번호가 비어 다시 초대하기 전에는 알릴 길이 없다. 수리 종료({@code
 *       CLOSE_CONFIRM})에는 쓰지 않는다(물을 상대가 처음부터 없을 때만, #113 ③'). 거주 종료 요청·정산 끝내기는 연결 전 이유가 먼저다. 회원의 문자
 *       끔({@code smsEnabled})은 수신 거부가 아니다(03 K). 기다리는 요청이 있을 때의 판단({@code canGoSolo})은 따로다
 *   <li>연결 전({@code INVITED}): 거주 종료 요청과 정산 끝내기에서만 연다, 성립 시각 없음({@link SoloReason#NOT_CONNECTED}).
 *       03 A "이사함 기록"(세입자 측이 없거나 연결 전이면 바로 거주 종료)이고, 03 1-4가 연결 전 상대를 기다리는 것은 링크로 볼 수 있는 기록뿐이라서다.
 *       시각을 두지 않는 까닭: 거주 종료 요청은 연결 전 상대가 링크로 답할 기록이 없어 "그 뒤 상대 행동"을 확인할 대상이 없고, 연결은 호실을 잠그고 연결됨으로
 *       바꾸며 이 판단도 호실을 잠근 뒤다. 수신 거부로 번호를 비운 초대됨 자리(03 K)도 연결 전이라 같다. 링크로 볼 수 있는 기록(하자·점검·수리 종료)은 열지
 *       않는다(72시간 뒤 "아직 연결하지 않았어요", 03 1-1 ⑥, 요청 이력이 필요함). 정산 끝내기는 03 1-4 ③ "거주 종료 뒤에도 연결 전이면 정산은 혼자
 *       정리하고 바로 혼자 끝낼 수 있다"를 따른다. 연결 전 상대에게는 돈 요청이 없어(03 1-4 ②) 그 뒤 상대 행동을 확인할 대상이 없다. 거주 종료 뒤인지와
 *       끝내기 화면은 settlement가 본다(decisions 2026-11-29 정산 끝내기 연결 전)
 *   <li>미확인·문자 안 감: 여기서 열지 않는다. 이 건의 요청 이력과 기한·전달 결과가 있어야 해 요청 기준 판단({@code canGoSolo})이 본다(미확인은 요청
 *       상태, 문자 안 감은 {@link #undelivered})
 *   <li>초대 거절({@code REJECTED}): 아직 열지 않는다. 이유 값({@link SoloReason#INVITE_REJECTED})과 거절 때 요청 닫기·링크
 *       무효 계약은 있지만, room의 거절 저장이 그것을 부르기 전에 열면 닫히지 않은 요청과 링크가 남은 채 혼자 진행이 된다(#421 조건 1·5, #392 Q2,
 *       H-1 PR-b에서 연다)
 * </ul>
 *
 * <p>위 세 자리 상태는 서로 겹치지 않아 이유가 둘 이상 성립하지 않는다. 이유가 겹칠 때 고르는 법(03 "확인 없음 화면 표시" ⑤의 "가장 최근")은 기록 이유를 열
 * 때 정한다.
 *
 * <p>상대 쪽 사정만 본다. 그 건의 상태·행동하는 측의 권한·{@code since} 뒤 상대 행동·거주 종료·정산 완료는 부르는 도메인 규칙이 본다.
 */
public final class SoloRule {

  /** 혼자 진행이 열리는 요청 종류(decisions "늘 지키는 원칙" 4: 하자·종료·점검·정산 끝내기·거주 종료). */
  private static final Set<RequestKind> SOLO_KINDS =
      EnumSet.of(
          RequestKind.DEFECT_CONFIRM,
          RequestKind.CLOSE_CONFIRM,
          RequestKind.INSPECTION_CONFIRM,
          RequestKind.SETTLE_FINISH,
          RequestKind.END_REQUEST);

  /**
   * 상대 공유 중단을 혼자 진행 이유로 쓰지 않는 종류(03 1-1 ④, B). 수리 종료는 공유 중단을 "잠시 안 봄"으로 보고 물을 상대가 있는 공유 기록으로
   * 둔다(#113 ③').
   */
  private static final Set<RequestKind> NOT_BY_SHARING_STOPPED =
      EnumSet.of(RequestKind.SETTLE_FINISH, RequestKind.END_REQUEST, RequestKind.CLOSE_CONFIRM);

  /**
   * 상대가 연결 전이어도 바로 혼자 진행하는 종류(03 A "이사함 기록", 03 1-4 ③ 정산 끝내기). 링크로 볼 수 있는 기록은 요청 이력이 있어야 한다(03 1-1
   * ⑥, 1-4).
   */
  private static final Set<RequestKind> BY_NOT_CONNECTED =
      EnumSet.of(RequestKind.END_REQUEST, RequestKind.SETTLE_FINISH);

  /**
   * 성립 시각 없이 돌려줄 수 있는 이유. 상대 없음·상대 탈퇴·초대 거절은 상대가 이 호실에서 행동할 수 없고, 수신 거부는 번호를 비워 다시 초대하기 전에는 연결 전
   * 자리에 닿을 길이 없으며(다시 초대하면 번호가 생겨 이 이유가 풀림), 연결 전은 그 이유를 여는 종류(거주 종료 요청·정산 끝내기)에 상대가 링크로 답할 기록이 없다.
   */
  private static final Set<SoloReason> WITHOUT_SINCE =
      EnumSet.of(
          SoloReason.NO_COUNTERPART,
          SoloReason.NOT_CONNECTED,
          SoloReason.COUNTERPART_WITHDRAWN,
          SoloReason.INVITE_REJECTED,
          SoloReason.OPTED_OUT);

  /** 수신 거부(03 1-1 ②)를 쓰지 않는 종류. 수리 종료는 물을 상대가 처음부터 없을 때만 혼자 종료한다(#113 ③', #83). */
  private static final Set<RequestKind> NOT_BY_OPTED_OUT = EnumSet.of(RequestKind.CLOSE_CONFIRM);

  private SoloRule() {}

  /**
   * 문자가 가지 않음(03 1-1 ⑤)을 쓰지 않는 종류. 거주 종료 요청은 실제로 사는 사람의 기록 권한을 닫는 일이라 ⑤로 혼자 적용하지 않고, 수리 종료는 연락할 수
   * 없어도 혼자 종료하지 않는다(03 1-1, #113 ③').
   */
  private static final Set<RequestKind> NOT_BY_UNDELIVERED =
      EnumSet.of(RequestKind.END_REQUEST, RequestKind.CLOSE_CONFIRM);

  /**
   * 기다리는 요청이 문자가 가지 않음(03 1-1 ⑤, 06 NOTI-6a)으로 혼자 진행할 수 있나. 마지막 문자 통지가 <b>다시 보낸 통지</b>이고 그것이 최종
   * 실패했으며(통지 상태 {@code FAILED}: 업체 거절, 전달 실패 결과, 결과를 확인 기한까지 모름, 다시 시도 포기. 03 1-1 "결과를 3일 동안 모르면 최종
   * 실패", 04 4-2) 기다림이 시작되지 않았을 때만 연다. 성립 시각은 그 실패 시각이다.
   *
   * <p>기다림이 시작됐으면(전달·열람·문자를 끈 회원의 알림) 상대가 받은 것이라 이 이유가 아니고 미확인 타이머를 따른다. 보내기 전 취소는 최종 실패가 아니다(마지막
   * 문자 통지에서 빠짐). 상대 미확인으로 바꾸지 않는다(NOTI-6a "상대 미확인이라고 표시하지 않는다").
   *
   * <p>그 실패가 받는 사람 탓이 아닌 원인(운영 원인, 확인됐든 아니든)이면 열지 않는다(#588): 받는 사람이 닿지 않은 근거가 아니라 우리 쪽 문제라서다. 확인된
   * 운영 원인이면 보낸 사람이 한 번 더 다시 보낼 수 있다({@code NoticeResendEligibility}).
   *
   * @param lastSmsResend 마지막 문자 통지가 다시 보낸 통지인가
   * @param lastSmsFailedAt 그 통지가 최종 실패한 시각(실패가 아니면 null)
   * @param lastSmsFailureCause 그 실패의 원인(받는 사람 탓이거나 모르면 null)
   */
  public static SoloCheck undelivered(
      RequestKind kind,
      boolean waitStarted,
      boolean lastSmsResend,
      Instant lastSmsFailedAt,
      NoticeFailureCause lastSmsFailureCause) {
    Objects.requireNonNull(kind, "kind");
    if (!SOLO_KINDS.contains(kind)
        || NOT_BY_UNDELIVERED.contains(kind)
        || waitStarted
        || !lastSmsResend
        || lastSmsFailedAt == null
        || lastSmsFailureCause != null) {
      return SoloCheck.notYet(null);
    }
    return SoloCheck.allowedSince(SoloReason.SMS_UNDELIVERED, lastSmsFailedAt);
  }

  /**
   * 상대가 문자를 그만 받아 번호를 비운 초대됨 자리라 수신 거부(03 1-1 ②)로 혼자 진행할 수 있나. 바로 혼자 진행({@link #direct})과 기다리는 요청의
   * 판단({@code canGoSolo}, #83 (가) 7267644597)이 같이 쓴다. 성립 시각이 없다: 시각 뒤 상대 행동을 보지 않고 지금 그 자리가 번호를 비운
   * 초대됨인지만 본다(다시 초대해 번호가 생기면 풀림). 수리 종료({@code CLOSE_CONFIRM})는 빼고 혼자 진행이 열리지 않는 종류도 열지 않는다.
   */
  public static SoloCheck optedOut(RoomParties parties, RequestKind kind) {
    Objects.requireNonNull(parties, "parties");
    Objects.requireNonNull(kind, "kind");
    PartyFacts counterpart = parties.counterpart();
    return SOLO_KINDS.contains(kind)
            && !NOT_BY_OPTED_OUT.contains(kind)
            && counterpart.presence() == PartyPresence.INVITED
            && counterpart.optedOut()
        ? SoloCheck.allowedBecause(SoloReason.OPTED_OUT)
        : SoloCheck.notYet(null);
  }

  /** 기한이 지나 미확인이 되면 혼자 진행이 열리는 요청 종류인가(하자·종료·점검·정산 끝내기·거주 종료). */
  public static boolean opensSolo(RequestKind kind) {
    return SOLO_KINDS.contains(kind);
  }

  /** 이 종류를 대신해 요청 없이 바로 혼자 진행할 수 있나. {@code parties}는 행동하는 측이 {@code mine}이다. */
  public static SoloCheck direct(RoomParties parties, RequestKind kind) {
    Objects.requireNonNull(parties, "parties");
    Objects.requireNonNull(kind, "kind");
    if (!SOLO_KINDS.contains(kind)) {
      return SoloCheck.notYet(null);
    }
    PartyFacts counterpart = parties.counterpart();
    SoloCheck check =
        switch (counterpart.presence()) {
          case EMPTY, NUMBER_ONLY -> SoloCheck.allowedBecause(SoloReason.NO_COUNTERPART);
          case CONNECTED ->
              parties.counterpartSharingStoppedApplies() && !NOT_BY_SHARING_STOPPED.contains(kind)
                  ? SoloCheck.allowedSince(
                      SoloReason.SHARING_STOPPED, counterpart.sharingStoppedAt())
                  : SoloCheck.notYet(null);
          case INVITED ->
              BY_NOT_CONNECTED.contains(kind)
                  ? SoloCheck.allowedBecause(SoloReason.NOT_CONNECTED)
                  : optedOut(parties, kind);
          case WITHDRAWN -> SoloCheck.allowedBecause(SoloReason.COUNTERPART_WITHDRAWN);
          // 거절은 room의 거절 저장이 요청 닫기·링크 무효를 부른 뒤 연다(클래스 설명)
          case REJECTED -> SoloCheck.notYet(null);
        };
    return requireDirectContract(check);
  }

  /**
   * 바로 혼자 진행 결과가 계약을 지키나. 허용인데 성립 시각이 없으면 시각 없이 돌려줄 수 있는 이유(상대 없음·상대 탈퇴)여야 한다. 아니면 부르는 쪽이 "그 뒤로 상대
   * 행동"을 확인하지 못한 채 열게 되므로 {@code IllegalStateException}이다(구현 버그).
   */
  public static SoloCheck requireDirectContract(SoloCheck check) {
    if (check.allowed() && check.since() == null && !WITHOUT_SINCE.contains(check.reason())) {
      throw new IllegalStateException(check.reason() + "는 성립 시각 없이 바로 혼자 진행할 수 없어요");
    }
    return check;
  }
}
