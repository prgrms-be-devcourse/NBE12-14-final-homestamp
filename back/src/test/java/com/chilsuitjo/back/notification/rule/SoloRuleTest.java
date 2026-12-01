package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.dto.SoloCheck;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 요청 없이 바로 혼자 진행(03 1-1, 1-4, 06 REP-5e, #113 Q5). */
class SoloRuleTest {

  private static final Instant STOPPED = Instant.parse("2026-11-20T03:00:00Z");

  @ParameterizedTest
  @EnumSource(
      value = PartyPresence.class,
      names = {"EMPTY", "NUMBER_ONLY"})
  void 상대가_없으면_성립_시각_없이_바로_혼자_진행한다(PartyPresence presence) {
    SoloCheck check = SoloRule.direct(parties(seat(presence, null)), RequestKind.CLOSE_CONFIRM);

    assertThat(check).isEqualTo(SoloCheck.allowedBecause(SoloReason.NO_COUNTERPART));
    assertThat(check.since()).isNull();
  }

  @Test
  void 상대가_연결_전이면_거주_종료는_바로_혼자_진행한다() {
    // 03 A "이사함 기록": 연결 전이면 바로. 거주 종료 요청에는 연결 전 상대가 링크로 답할 기록이 없어 성립 시각이 없다
    SoloCheck check =
        SoloRule.direct(parties(seat(PartyPresence.INVITED, null)), RequestKind.END_REQUEST);

    assertThat(check).isEqualTo(SoloCheck.allowedBecause(SoloReason.NOT_CONNECTED));
    assertThat(check.since()).isNull();
  }

  @Test
  void 상대가_연결_전이면_정산_끝내기는_바로_혼자_진행한다() {
    // 03 1-4 ③ "거주 종료 뒤에도 연결 전이면 정산은 혼자 정리하고 바로 혼자 끝낼 수 있다". 연결 전 상대에게는 돈 요청이 없어 성립 시각이 없다
    SoloCheck check =
        SoloRule.direct(parties(seat(PartyPresence.INVITED, null)), RequestKind.SETTLE_FINISH);

    assertThat(check).isEqualTo(SoloCheck.allowedBecause(SoloReason.NOT_CONNECTED));
    assertThat(check.since()).isNull();
  }

  @ParameterizedTest
  @EnumSource(
      value = RequestKind.class,
      names = {"DEFECT_CONFIRM", "CLOSE_CONFIRM", "INSPECTION_CONFIRM"})
  void 상대가_연결_전이면_링크로_볼_수_있는_기록은_바로_열지_않는다(RequestKind kind) {
    // 링크로 볼 수 있는 기록은 03 1-1 ⑥(72시간 뒤 "아직 연결하지 않았어요", 요청 이력이 필요)
    assertThat(SoloRule.direct(parties(seat(PartyPresence.INVITED, null)), kind))
        .isEqualTo(SoloCheck.notYet(null));
  }

  @ParameterizedTest
  @EnumSource(
      value = PartyPresence.class,
      names = {"REJECTED"})
  void 상대가_거절이면_거주_종료도_바로_열지_않는다(PartyPresence presence) {
    assertThat(SoloRule.direct(parties(seat(presence, null)), RequestKind.END_REQUEST))
        .isEqualTo(SoloCheck.notYet(null));
  }

  @ParameterizedTest
  @EnumSource(
      value = PartyPresence.class,
      names = {"REJECTED"})
  void 상대가_거절이면_정산_끝내기도_바로_열지_않는다(PartyPresence presence) {
    // 거절은 #421 조건 5(정산 끝내기는 따로). 탈퇴는 다섯 종류 모두 연다(아래, #432 (가))
    assertThat(SoloRule.direct(parties(seat(presence, null)), RequestKind.SETTLE_FINISH))
        .isEqualTo(SoloCheck.notYet(null));
  }

  @Test
  void 연결된_상대면_정산_끝내기는_바로_열지_않는다() {
    // 끝내기 전에 연결하면 연결된 상대의 규칙(03 1-4 ③ 끝 문장)
    assertThat(
            SoloRule.direct(
                parties(seat(PartyPresence.CONNECTED, null)), RequestKind.SETTLE_FINISH))
        .isEqualTo(SoloCheck.notYet(null));
  }

  @Test
  void 상대가_공유를_그만뒀으면_그만둔_시각부터_혼자_진행한다() {
    SoloCheck check =
        SoloRule.direct(
            parties(seat(PartyPresence.CONNECTED, STOPPED)), RequestKind.DEFECT_CONFIRM);

    assertThat(check).isEqualTo(SoloCheck.allowedSince(SoloReason.SHARING_STOPPED, STOPPED));
    assertThat(check.since()).isEqualTo(STOPPED);
  }

  @ParameterizedTest
  @EnumSource(
      value = RequestKind.class,
      names = {"DEFECT_CONFIRM", "INSPECTION_CONFIRM"})
  void 공유_중단은_하자_점검_확인에_쓴다(RequestKind kind) {
    assertThat(SoloRule.direct(parties(seat(PartyPresence.CONNECTED, STOPPED)), kind))
        .isEqualTo(SoloCheck.allowedSince(SoloReason.SHARING_STOPPED, STOPPED));
  }

  @Test
  void 그만둔_시각이_없거나_다시_공유했으면_공유_중단으로_열지_않는다() {
    // 다시 공유하면 sharing_stopped_at이 비워진다(05 party). 시각 없는 공유 중단은 이유가 아니다
    SoloCheck check =
        SoloRule.direct(parties(seat(PartyPresence.CONNECTED, null)), RequestKind.CLOSE_CONFIRM);

    assertThat(check).isEqualTo(SoloCheck.notYet(null));
  }

  @ParameterizedTest
  @EnumSource(
      value = RequestKind.class,
      names = {"SETTLE_FINISH", "END_REQUEST", "CLOSE_CONFIRM"})
  void 공유_중단은_정산_끝내기_거주_종료_요청_수리_종료에는_쓰지_않는다(RequestKind kind) {
    // 수리 종료는 물을 상대가 처음부터 없을 때만 혼자 종료한다(#113 ③')
    SoloCheck check = SoloRule.direct(parties(seat(PartyPresence.CONNECTED, STOPPED)), kind);

    assertThat(check).isEqualTo(SoloCheck.notYet(null));
  }

  @ParameterizedTest
  @EnumSource(
      value = RequestKind.class,
      names = {"SETTLE_FINISH", "END_REQUEST", "DEFECT_CONFIRM", "INSPECTION_CONFIRM"})
  void 상대_없음은_혼자_진행이_열리는_종류_모두에_쓴다(RequestKind kind) {
    assertThat(SoloRule.direct(parties(PartyFacts.empty()), kind))
        .isEqualTo(SoloCheck.allowedBecause(SoloReason.NO_COUNTERPART));
  }

  @ParameterizedTest
  @EnumSource(
      value = RequestKind.class,
      names = {
        "SITUATION_CHECK",
        "CORRECTION_CONFIRM",
        "AMOUNT_CONFIRM",
        "PROPOSAL",
        "RECEIPT_CONFIRM",
        "PROGRESS_CHECK"
      })
  void 혼자_진행이_열리지_않는_종류는_상대가_없어도_열지_않는다(RequestKind kind) {
    // decisions "늘 지키는 원칙" 4: 혼자 진행은 하자·종료·점검·정산 끝내기·거주 종료만
    assertThat(SoloRule.direct(parties(PartyFacts.empty()), kind))
        .isEqualTo(SoloCheck.notYet(null));
  }

  @ParameterizedTest
  @EnumSource(
      value = RequestKind.class,
      names = {
        "DEFECT_CONFIRM",
        "CLOSE_CONFIRM",
        "INSPECTION_CONFIRM",
        "SETTLE_FINISH",
        "END_REQUEST"
      })
  void 상대가_탈퇴했으면_다섯_종류_모두_시각_없이_바로_혼자_진행한다(RequestKind kind) {
    // 03 6-4 "남은 사람은 혼자 진행 가능(③)". 수리 종료의 혼자 종료도 ③을 쓴다(03 1-1)
    assertThat(SoloRule.direct(parties(seat(PartyPresence.WITHDRAWN, null)), kind))
        .isEqualTo(SoloCheck.allowedBecause(SoloReason.COUNTERPART_WITHDRAWN));
  }

  @Test
  void 탈퇴한_상대의_남은_공유_중단_시각이_아니라_탈퇴로_연다() {
    SoloCheck check =
        SoloRule.direct(
            parties(seat(PartyPresence.WITHDRAWN, STOPPED)), RequestKind.DEFECT_CONFIRM);

    assertThat(check).isEqualTo(SoloCheck.allowedBecause(SoloReason.COUNTERPART_WITHDRAWN));
  }

  @Test
  void 상대가_탈퇴해도_혼자_진행이_없는_종류는_열지_않는다() {
    assertThat(SoloRule.direct(parties(seat(PartyPresence.WITHDRAWN, null)), RequestKind.PROPOSAL))
        .isEqualTo(SoloCheck.notYet(null));
  }

  @Test
  void 초대를_거절한_상대는_열지_않는다() {
    SoloCheck check =
        SoloRule.direct(parties(seat(PartyPresence.REJECTED, null)), RequestKind.CLOSE_CONFIRM);

    assertThat(check).isEqualTo(SoloCheck.notYet(null));
  }

  @ParameterizedTest
  @EnumSource(
      value = RequestKind.class,
      names = {"DEFECT_CONFIRM", "INSPECTION_CONFIRM"})
  void 문자를_그만_받아_번호를_비운_초대됨_자리면_수신_거부로_바로_혼자_진행한다(RequestKind kind) {
    // 03 1-1 ②, #83 7258751441: 번호가 비어 다시 초대하기 전에는 알릴 길이 없다. 성립 시각은 없다
    assertThat(SoloRule.direct(parties(optedOut()), kind))
        .isEqualTo(SoloCheck.allowedBecause(SoloReason.OPTED_OUT));
  }

  @Test
  void 수신_거부도_수리_종료는_혼자_하지_않고_거주_종료와_정산_끝내기는_연결_전이_먼저다() {
    assertThat(SoloRule.direct(parties(optedOut()), RequestKind.CLOSE_CONFIRM))
        .isEqualTo(SoloCheck.notYet(null));
    assertThat(SoloRule.direct(parties(optedOut()), RequestKind.END_REQUEST))
        .isEqualTo(SoloCheck.allowedBecause(SoloReason.NOT_CONNECTED));
    assertThat(SoloRule.direct(parties(optedOut()), RequestKind.SETTLE_FINISH))
        .isEqualTo(SoloCheck.allowedBecause(SoloReason.NOT_CONNECTED));
    assertThat(SoloRule.direct(parties(optedOut()), RequestKind.CORRECTION_CONFIRM))
        .isEqualTo(SoloCheck.notYet(null));
  }

  @Test
  void 회원의_문자_끔은_수신_거부가_아니다() {
    // 03 K: smsEnabled=false인 연결된 상대는 서비스 안 알림을 받는다
    PartyFacts smsOff =
        new PartyFacts(
            UUID.randomUUID(),
            UUID.randomUUID(),
            PartyPresence.CONNECTED,
            null,
            false,
            false,
            null);

    assertThat(SoloRule.direct(parties(smsOff), RequestKind.DEFECT_CONFIRM))
        .isEqualTo(SoloCheck.notYet(null));
  }

  private static PartyFacts optedOut() {
    return new PartyFacts(UUID.randomUUID(), null, PartyPresence.INVITED, null, false, true, null);
  }

  @ParameterizedTest
  @EnumSource(
      value = SoloReason.class,
      names = {
        "NO_COUNTERPART",
        "NOT_CONNECTED",
        "COUNTERPART_WITHDRAWN",
        "INVITE_REJECTED",
        "OPTED_OUT"
      },
      mode = EnumSource.Mode.EXCLUDE)
  void 성립_시각_없이_돌려줄_수_없는_이유는_계약_위반이다(SoloReason reason) {
    assertThatThrownBy(() -> SoloRule.requireDirectContract(SoloCheck.allowedBecause(reason)))
        .isInstanceOf(IllegalStateException.class);
    assertThat(SoloRule.requireDirectContract(SoloCheck.allowedSince(reason, STOPPED)).since())
        .isEqualTo(STOPPED);
  }

  @ParameterizedTest
  @EnumSource(
      value = SoloReason.class,
      names = {
        "NO_COUNTERPART",
        "NOT_CONNECTED",
        "COUNTERPART_WITHDRAWN",
        "INVITE_REJECTED",
        "OPTED_OUT"
      })
  void 상대가_행동할_수_없는_이유는_성립_시각이_없어도_된다(SoloReason reason) {
    assertThat(SoloRule.requireDirectContract(SoloCheck.allowedBecause(reason)).allowed()).isTrue();
  }

  @Test
  void 불가_결과에는_이유와_성립_시각을_담을_수_없다() {
    assertThatThrownBy(() -> new SoloCheck(false, SoloReason.SHARING_STOPPED, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SoloCheck(false, null, null, STOPPED))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SoloCheck(true, null, null, null))
        .isInstanceOf(NullPointerException.class);
  }

  private static PartyFacts seat(PartyPresence presence, Instant sharingStoppedAt) {
    UUID memberId =
        presence == PartyPresence.CONNECTED || presence == PartyPresence.WITHDRAWN
            ? UUID.randomUUID()
            : null;
    return new PartyFacts(
        UUID.randomUUID(), memberId, presence, sharingStoppedAt, false, false, null);
  }

  private static RoomParties parties(PartyFacts counterpart) {
    PartyFacts mine =
        new PartyFacts(
            UUID.randomUUID(), UUID.randomUUID(), PartyPresence.CONNECTED, null, true, false, null);
    return new RoomParties(RoomPhase.LIVING, mine, counterpart);
  }

  @org.junit.jupiter.api.Test
  void 문자가_가지_않음은_다시_보낸_통지의_최종_실패이고_기다림_전이며_거주_종료와_수리_종료에는_없다() {
    java.time.Instant at = java.time.Instant.parse("2026-11-30T01:00:00Z");
    org.assertj.core.api.Assertions.assertThat(
            SoloRule.undelivered(RequestKind.SETTLE_FINISH, false, true, at, null))
        .isEqualTo(SoloCheck.allowedSince(SoloReason.SMS_UNDELIVERED, at));
    org.assertj.core.api.Assertions.assertThat(
            SoloRule.undelivered(RequestKind.SETTLE_FINISH, false, false, at, null).allowed())
        .as("처음 통지의 실패")
        .isFalse();
    org.assertj.core.api.Assertions.assertThat(
            SoloRule.undelivered(RequestKind.SETTLE_FINISH, false, true, null, null).allowed())
        .as("다시 보낸 것이 아직 실패 아님")
        .isFalse();
    org.assertj.core.api.Assertions.assertThat(
            SoloRule.undelivered(RequestKind.SETTLE_FINISH, true, true, at, null).allowed())
        .as("기다림 시작 뒤")
        .isFalse();
    // 받는 사람 탓이 아닌 원인(확인됐든 아니든)의 실패는 문자가 가지 않음의 근거가 아니다(#588)
    for (NoticeFailureCause cause : NoticeFailureCause.values()) {
      org.assertj.core.api.Assertions.assertThat(
              SoloRule.undelivered(RequestKind.SETTLE_FINISH, false, true, at, cause).allowed())
          .as(cause.name())
          .isFalse();
    }
    for (RequestKind kind :
        java.util.List.of(
            RequestKind.END_REQUEST,
            RequestKind.CLOSE_CONFIRM,
            RequestKind.AMOUNT_CONFIRM,
            RequestKind.PROPOSAL)) {
      org.assertj.core.api.Assertions.assertThat(
              SoloRule.undelivered(kind, false, true, at, null).allowed())
          .as(kind.name())
          .isFalse();
    }
  }
}
