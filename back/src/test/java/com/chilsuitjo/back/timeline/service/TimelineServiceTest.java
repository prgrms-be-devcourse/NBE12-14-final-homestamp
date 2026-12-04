package com.chilsuitjo.back.timeline.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chilsuitjo.back.action.dto.ActionEntry;
import com.chilsuitjo.back.action.dto.ActionTarget;
import com.chilsuitjo.back.action.repository.SupplementRepository;
import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.action.service.ActionReader;
import com.chilsuitjo.back.action.service.SupplementReader;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.PartyFacts;
import com.chilsuitjo.back.notification.dto.RoomParties;
import com.chilsuitjo.back.notification.rule.PartyPresence;
import com.chilsuitjo.back.notification.rule.RoomPhase;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.photo.dto.ErasedPhoto;
import com.chilsuitjo.back.photo.service.WithdrawalErasedPhotos;
import com.chilsuitjo.back.room.dto.RoomAccess;
import com.chilsuitjo.back.room.rule.PartyStatus;
import com.chilsuitjo.back.room.rule.RoomStatus;
import com.chilsuitjo.back.room.service.RoomAccessService;
import com.chilsuitjo.back.timeline.dto.RoomTimeline;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 경과 중 API로 만들기 어려운 갈래(지운 사진 흔적, 호실 대상 행동). */
class TimelineServiceTest {

  private static final Instant T0 = Instant.parse("2026-11-27T01:00:00Z");

  private final UUID room = UUID.randomUUID();
  private final UUID member = UUID.randomUUID();
  private final RoomAccessService access = mock(RoomAccessService.class);
  private final CounterpartReader parties = mock(CounterpartReader.class);
  private final ActionReader actions = mock(ActionReader.class);
  private final WithdrawalErasedPhotos withdrawalErased = mock(WithdrawalErasedPhotos.class);
  private final TimelineService service =
      new TimelineService(
          access,
          parties,
          actions,
          new SupplementReader(mock(SupplementRepository.class)),
          withdrawalErased);
  private final List<ActionEntry> log = new ArrayList<>();

  @BeforeEach
  void setUp() {
    when(access.require(room, member))
        .thenReturn(
            new RoomAccess(
                room,
                member,
                UUID.randomUUID(),
                PartySide.TENANT,
                PartyStatus.CONNECTED,
                RoomStatus.LIVING,
                null,
                PartyStatus.CONNECTED,
                null));
    PartyFacts connected =
        new PartyFacts(
            UUID.randomUUID(),
            UUID.randomUUID(),
            PartyPresence.CONNECTED,
            null,
            false,
            false,
            null);
    when(parties.read(room, PartySide.TENANT))
        .thenReturn(new RoomParties(RoomPhase.values()[0], connected, connected));
    when(actions.findByRoom(room)).thenReturn(log);
  }

  @Test
  void 지운_사진은_사유와_지운_측과_시각을_흔적으로_남긴다() {
    UUID kept = UUID.randomUUID();
    UUID erased = UUID.randomUUID();
    UUID byOps = UUID.randomUUID();
    UUID repair = UUID.randomUUID();
    log.add(
        entry(
            1,
            ActionType.REGISTER,
            ActionTarget.repairCase(repair),
            Map.of(
                "photos",
                List.of(photo(kept, 0), photo(erased, 1), photo(byOps, 2)),
                "answer",
                "ACK")));
    log.add(entry(2, ActionType.ERASE_PHOTO, ActionTarget.photo(erased), Map.of()));
    log.add(byOperator(3, ActionTarget.photo(byOps)));

    RoomTimeline result = service.timeline(room, member);

    RoomTimeline.Item registered = result.items().getFirst();
    assertThat(registered.target().kind()).isEqualTo(TargetKind.REPAIR_CASE);
    assertThat(registered.target().id()).isEqualTo(repair);
    assertThat(registered.payload()).containsOnlyKeys("answer");
    assertThat(registered.photos())
        .extracting(RoomTimeline.Photo::photoId)
        .containsExactly(kept, erased, byOps);
    assertThat(registered.photos().get(0).erased()).isNull();
    // 올린 측이 지웠으면 개인정보 사유와 그 측(회원 화면·내려받기와 같음, #691)
    assertThat(registered.photos().get(1).erased())
        .isEqualTo(
            new RoomTimeline.Erased(
                PartySide.TENANT, T0.plusSeconds(2), RoomTimeline.EraseReason.PRIVACY));
    // 다른 사람의 요청으로 운영이 지웠으면 그 사유를 담고 측을 보이지 않는다(불변식 16, PHO-7)
    assertThat(registered.photos().get(2).erased())
        .isEqualTo(
            new RoomTimeline.Erased(null, T0.plusSeconds(3), RoomTimeline.EraseReason.THIRD_PARTY));
  }

  @Test
  void 탈퇴로_지운_지불_증빙은_행동이_없어도_탈퇴_사유와_올린_측으로_흔적을_남긴다() {
    UUID kept = UUID.randomUUID();
    UUID evidence = UUID.randomUUID();
    UUID payment = UUID.randomUUID();
    log.add(
        entry(
            1,
            ActionType.REGISTER,
            ActionTarget.payment(payment),
            Map.of("photos", List.of(photo(kept, 0), photo(evidence, 1)))));
    // 탈퇴는 ERASE_PHOTO를 남기지 않고 공개 상태만 바꾼다(KEEP-4b, #789)
    when(withdrawalErased.of(room))
        .thenReturn(
            Map.of(
                evidence,
                new ErasedPhoto(
                    PartySide.LANDLORD,
                    T0.plusSeconds(30),
                    com.chilsuitjo.back.photo.rule.EraseReason.WITHDRAWAL)));

    RoomTimeline result = service.timeline(room, member);

    List<RoomTimeline.Photo> photos = result.items().getFirst().photos();
    assertThat(photos.get(0).erased()).isNull();
    // 내려받기와 같은 흔적(#823)
    assertThat(photos.get(1).erased())
        .isEqualTo(
            new RoomTimeline.Erased(
                PartySide.LANDLORD, T0.plusSeconds(30), RoomTimeline.EraseReason.WITHDRAWAL));
  }

  @Test
  void 호실_기록이_대상이거나_대상이_없는_행동은_대상이_없다() {
    log.add(entry(1, ActionType.MOVE_OUT, ActionTarget.roomRecord(room), Map.of()));
    log.add(entry(2, ActionType.MOVE_OUT, null, Map.of()));

    RoomTimeline result = service.timeline(room, member);

    assertThat(result.mySide()).isEqualTo(PartySide.TENANT);
    assertThat(result.asOf()).isNull();
    assertThat(result.items()).hasSize(2).allSatisfy(i -> assertThat(i.target()).isNull());
  }

  private static Map<String, Object> photo(UUID id, int order) {
    return Map.of("photoId", id.toString(), "originalSha256", "a".repeat(64), "sortOrder", order);
  }

  private ActionEntry entry(
      long seq, ActionType type, ActionTarget target, Map<String, Object> payload) {
    return new ActionEntry(
        UUID.randomUUID(),
        room,
        seq,
        type,
        PartySide.TENANT,
        member.toString(),
        "k" + seq,
        UUID.randomUUID(),
        target,
        null,
        null,
        null,
        payload,
        T0.plusSeconds(seq));
  }

  /** 운영 명령(PHO-7)의 사진 지우기. 측이 없고 주체 키가 {@code ops:<담당>}이다. */
  private ActionEntry byOperator(long seq, ActionTarget target) {
    return new ActionEntry(
        UUID.randomUUID(),
        room,
        seq,
        ActionType.ERASE_PHOTO,
        null,
        "ops:test",
        "k" + seq,
        UUID.randomUUID(),
        target,
        null,
        null,
        null,
        Map.of(),
        T0.plusSeconds(seq));
  }
}
