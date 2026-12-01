package com.chilsuitjo.back.room.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.BusinessException;
import com.chilsuitjo.back.global.error.ErrorCode;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 호실 정보 고치기 규칙(03 A "호실 정보 고치기", 06 ROOM-1c·1d, #752). */
class RoomInfoTransitionsTest {

  private static final PartySide TENANT = PartySide.TENANT;
  private static final PartySide LANDLORD = PartySide.LANDLORD;

  private final RoomInfoTransitions rules = new RoomInfoTransitions();

  @Test
  void 처음_알리기_전_만든_측은_주소와_별칭을_고친다() {
    RoomInfoState next =
        rules.apply(state(RoomStatus.LIVING, TENANT, PartyStatus.EMPTY), edit(TENANT, "B", "새"));

    assertThat(next.regionCode()).isEqualTo("B");
    assertThat(next.alias()).isEqualTo("새");
    assertThat(next.createdBySide()).isEqualTo(TENANT);
  }

  @Test
  void 번호만_넣은_상대_자리도_아직_알리기_전이다() {
    assertThat(
            RoomInfoTransitions.canEdit(state(RoomStatus.LIVING, TENANT, PartyStatus.NUMBER_ONLY)))
        .isTrue();
  }

  @ParameterizedTest
  @EnumSource(
      value = PartyStatus.class,
      names = {"EMPTY", "NUMBER_ONLY"},
      mode = EnumSource.Mode.EXCLUDE)
  void ROOM_1d_처음_알린_뒤의_상대_자리면_INVALID_STATE다(PartyStatus counterpart) {
    assertThat(RoomInfoTransitions.canEdit(state(RoomStatus.LIVING, TENANT, counterpart)))
        .isFalse();
    expect(
        ErrorCode.INVALID_STATE,
        () -> rules.apply(state(RoomStatus.LIVING, TENANT, counterpart), edit(TENANT, "B", "새")));
  }

  @ParameterizedTest
  @EnumSource(value = RoomStatus.class, names = "LIVING", mode = EnumSource.Mode.EXCLUDE)
  void 거주_중이_아니면_INVALID_STATE다(RoomStatus status) {
    expect(
        ErrorCode.INVALID_STATE,
        () -> rules.apply(state(status, TENANT, PartyStatus.EMPTY), edit(TENANT, "B", "새")));
  }

  @Test
  void 만든_측이_아니면_INVALID_STATE다() {
    RoomInfoState byOtherSide =
        new RoomInfoState(RoomStatus.LIVING, LANDLORD, TENANT, PartyStatus.EMPTY, "A", "옛");

    assertThat(RoomInfoTransitions.canEdit(byOtherSide)).isFalse();
    expect(ErrorCode.INVALID_STATE, () -> rules.apply(byOtherSide, edit(TENANT, "B", "새")));
  }

  @Test
  void 내_쪽_바꾸기는_협의_전이라_INVALID_STATE다() {
    expect(
        ErrorCode.INVALID_STATE,
        () ->
            rules.apply(
                state(RoomStatus.LIVING, TENANT, PartyStatus.EMPTY), edit(LANDLORD, "A", "옛")));
  }

  @Test
  void 모두_지금과_같으면_VALIDATION_FAILED다() {
    expect(
        ErrorCode.VALIDATION_FAILED,
        () ->
            rules.apply(
                state(RoomStatus.LIVING, TENANT, PartyStatus.EMPTY), edit(TENANT, "A", "옛")));
  }

  @Test
  void 다른_행동은_받지_않는다() {
    ActionEntry other = entry(ActionType.CREATE_ROOM, Map.of());

    expect(
        ErrorCode.INVALID_STATE,
        () -> rules.apply(state(RoomStatus.LIVING, TENANT, PartyStatus.EMPTY), other));
  }

  private static RoomInfoState state(RoomStatus status, PartySide side, PartyStatus counterpart) {
    return new RoomInfoState(status, side, side, counterpart, "A", "옛");
  }

  private static ActionEntry edit(PartySide side, String regionCode, String alias) {
    return entry(
        ActionType.EDIT_ROOM_INFO,
        Map.of(
            RoomInfoTransitions.AFTER,
            Map.of(
                RoomInfoTransitions.SIDE,
                side.name(),
                RoomInfoTransitions.REGION_CODE,
                regionCode,
                RoomInfoTransitions.ALIAS,
                alias)));
  }

  private static ActionEntry entry(ActionType type, Map<String, Object> payload) {
    return new ActionEntry(
        null,
        UUID.randomUUID(),
        0,
        type,
        TENANT,
        "member:x",
        null,
        null,
        null,
        null,
        null,
        null,
        payload,
        Instant.now());
  }

  private static void expect(ErrorCode code, Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.errorCode()).isEqualTo(code));
  }
}
