package com.chilsuitjo.back.photo.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import com.chilsuitjo.back.photo.repository.PhotoCountRepository;
import com.chilsuitjo.back.room.dto.RoomAccess;
import com.chilsuitjo.back.room.service.RoomAccessService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 사진 보이는 범위의 기준 시각({@code RoomAccess.counterpartCutoff}, #593). 상대가 탈퇴했으면 탈퇴자 자신의 지금 공유 중단 시각이고,
 * 아니면 두 측 중 이른 공유 중단 시각이다(decisions 2026-11-30 (라), 03 6-4). 보는 사람은 세입자, 탈퇴하는 상대는 집주인이다.
 *
 * <p>탈퇴 API를 거치지 않고 자리 행을 직접 바꿔 보이는 범위 판단만 본다(실제 탈퇴 경로는 {@code SharingStopFlowTest}). 탈퇴는 {@code
 * sharing_stopped_at}을 지우지 않는다(decisions 2026-11-26).
 */
class CounterpartCutoffTest extends PhotoAttachTestSupport {

  /** 세입자(보는 사람)가 그만둔 시각. */
  private static final Instant MINE_STOPPED = Instant.parse("2026-11-20T00:00:00Z");

  /** 집주인(탈퇴하는 상대)이 그만둔 시각. */
  private static final Instant THEIRS_STOPPED = Instant.parse("2026-11-22T00:00:00Z");

  @Autowired private RoomAccessService access;
  @Autowired private PhotoCountRepository counts;

  // ---- 기준 시각 ----

  @Test
  void 탈퇴가_없으면_두_측_중_이른_중단_시각이다() {
    stop(PartySide.TENANT, MINE_STOPPED);
    stop(PartySide.LANDLORD, THEIRS_STOPPED);

    assertThat(viewer().counterpartCutoff()).isEqualTo(MINE_STOPPED);
  }

  @Test
  void 나만_그만뒀고_상대가_탈퇴했으면_기준_시각이_없다() {
    stop(PartySide.TENANT, MINE_STOPPED);
    landlordWithdraws();

    assertThat(viewer().counterpartCutoff()).isNull();
  }

  @Test
  void 상대만_그만두고_탈퇴했으면_상대의_중단_시각이다() {
    stop(PartySide.LANDLORD, THEIRS_STOPPED);
    landlordWithdraws();

    assertThat(viewer().counterpartCutoff()).isEqualTo(THEIRS_STOPPED);
  }

  @Test
  void 둘_다_그만뒀고_상대가_탈퇴했으면_더_이른_내_시각이_아니라_상대의_시각이다() {
    stop(PartySide.TENANT, MINE_STOPPED);
    stop(PartySide.LANDLORD, THEIRS_STOPPED);
    landlordWithdraws();

    assertThat(viewer().counterpartCutoff()).isEqualTo(THEIRS_STOPPED);
  }

  // ---- 사진 카드·개수 ----

  @Test
  @Tag("invariant-18")
  void 내가_그만둔_동안_탈퇴자가_올린_사진은_보이고_탈퇴자_자신의_중단_뒤_사진은_계속_가려진다() {
    UUID duringMyStop = photo(MINE_STOPPED.plusSeconds(60));
    photo(THEIRS_STOPPED.plusSeconds(60));
    stop(PartySide.TENANT, MINE_STOPPED);
    stop(PartySide.LANDLORD, THEIRS_STOPPED);

    // 탈퇴 전에는 내 중단 시각이 기준이라 둘 다 가려진다
    assertThat(cards(viewer())).isEmpty();

    landlordWithdraws();

    assertThat(cards(viewer())).extracting(PhotoCard::id).containsExactly(duringMyStop);
  }

  @Test
  @Tag("invariant-18")
  void 사진_개수도_같은_기준으로_센다() {
    photo(MINE_STOPPED.plusSeconds(60));
    photo(THEIRS_STOPPED.plusSeconds(60));
    stop(PartySide.TENANT, MINE_STOPPED);
    stop(PartySide.LANDLORD, THEIRS_STOPPED);
    landlordWithdraws();
    RoomAccess viewer = viewer();

    int visible =
        counts.countVisible(
            room, viewer.side(), viewer.counterpartCutoff(), caseQuota().countedTargets());

    assertThat(visible).isEqualTo(1);
  }

  // ---- 준비 ----

  private RoomAccess viewer() {
    return access.require(room, tenant);
  }

  private List<PhotoCard> cards(RoomAccess viewer) {
    return photos.cards(viewer, List.of(caseTarget())).get(caseTarget());
  }

  /** 집주인이 수리 건에 올린 보통 사진. 붙인 때부터 상대에게 보이기 시작한다({@code released_at = created_at}). */
  private UUID photo(Instant createdAt) {
    return existingPhoto(caseTarget(), PartySide.LANDLORD, createdAt, false);
  }

  private void stop(PartySide side, Instant at) {
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND side = ?",
        Timestamp.from(at),
        room,
        side.name());
  }

  private void landlordWithdraws() {
    jdbc.update(
        "UPDATE state.party SET status = 'WITHDRAWN' WHERE room_record_id = ? AND side = 'LANDLORD'",
        room);
  }
}
