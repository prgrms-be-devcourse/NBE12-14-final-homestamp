package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.photo.service.PhotoThirdPartyService.EraseOutcome;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 사진 속 다른 사람의 지우기 요청(06 PHO-7·7a, OPS-3a, 불변식 16). 실제 DB·고정 시계({@code NOW} = 2026-11-26 12시 서울).
 * 기한은 받은 날 0시({@code app.zone})부터 {@code photo.third-party.deadline}(10일)이다.
 */
@AutoConfigureMockMvc
class PhotoThirdPartyEraseTest extends PhotoAttachTestSupport {

  private static final LocalDate TODAY = LocalDate.ofInstant(NOW, ZoneId.of("Asia/Seoul"));

  @Autowired private PhotoThirdPartyService thirdParty;
  @Autowired private MockMvc mvc;

  @Test
  void PHO_7_요청을_받으면_올린_측에만_사진을_대상으로_알린다() {
    UUID photo = photo();

    thirdParty.notifyRequested(photo);

    assertThat(notices("PHOTO_ERASE_REQUESTED"))
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("member_id")).isEqualTo(tenant);
          assertThat(row.get("target_kind")).isEqualTo("PHOTO");
          assertThat(row.get("target_id")).isEqualTo(photo);
        });
    assertThat(erasedAt(photo)).isNull();
    assertThat(actionTypes(photo)).isEmpty();
  }

  @Test
  void PHO_7_지운_사진과_없는_사진에는_요청을_알리지_않는다() {
    UUID erased = existingPhoto(caseTarget(), PartySide.TENANT, NOW.minusSeconds(60), true);

    assertRejected(() -> thirdParty.notifyRequested(erased), ErrorCode.ALREADY_ERASED, null);
    assertRejected(() -> thirdParty.notifyRequested(UUID.randomUUID()), ErrorCode.NOT_FOUND, null);
    assertThat(notices("PHOTO_ERASE_REQUESTED")).isEmpty();
  }

  @Test
  void PHO_7a_기한_전이면_아무것도_바꾸지_않는다() {
    UUID photo = photo();

    EraseOutcome outcome = thirdParty.eraseAfterDeadline(photo, "sejin", TODAY.minusDays(9));

    assertThat(outcome.erased()).isFalse();
    assertThat(outcome.dueAt())
        .isEqualTo(TODAY.plusDays(1).atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant());
    assertThat(erasedAt(photo)).isNull();
    assertThat(actionTypes(photo)).isEmpty();
    assertThat(fileDeletes(photo)).isEmpty();
  }

  @Test
  void PHO_7a_기한_뒤_운영_명령은_파일만_지우고_올린_측에만_알린다() throws Exception {
    UUID photo = photo();
    Map<String, Object> before = photoRow(photo);

    EraseOutcome outcome = thirdParty.eraseAfterDeadline(photo, "sejin", TODAY.minusDays(10));

    assertThat(outcome.erased()).isTrue();
    assertThat(outcome.replayed()).isFalse();
    assertThat(photoRow(photo)).isEqualTo(before);
    Map<String, Object> visibility =
        jdbc.queryForMap(
            "SELECT erased_at, erase_reason FROM state.photo_visibility WHERE photo_id = ?", photo);
    assertThat(instant(visibility.get("erased_at"))).isEqualTo(NOW);
    assertThat(visibility.get("erase_reason")).isEqualTo("THIRD_PARTY");
    assertThat(fileDeletes(photo)).hasSize(1);
    assertThat(
            jdbc.queryForMap(
                "SELECT type, actor_key, actor_side FROM record.action WHERE photo_id = ?", photo))
        .containsEntry("type", "ERASE_PHOTO")
        .containsEntry("actor_key", "ops:sejin")
        .containsEntry("actor_side", null);
    assertThat(notices("PHOTO_ERASED_ON_REQUEST"))
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("member_id")).isEqualTo(tenant);
          assertThat(row.get("target_id")).isEqualTo(photo);
        });
    assertThat(notices("PHOTO_ERASED")).isEmpty();

    // 흔적은 측 없이 사유·시각만(불변식 16, 08): 회원 주소 받기와 링크 열람
    for (UUID viewer : List.of(tenant, landlord)) {
      mvc.perform(
              post("/api/photos/view-urls")
                  .with(loginAs(viewer))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"photoIds\":[\"" + photo + "\"],\"variant\":\"THUMB\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.items[0].url").doesNotExist())
          .andExpect(jsonPath("$.items[0].erased.reason").value("THIRD_PARTY"))
          .andExpect(jsonPath("$.items[0].erased.side").doesNotExist());
    }
    assertThat(photos.linkPhotos(room, List.of(caseTarget())).get(caseTarget()))
        .singleElement()
        .satisfies(link -> {
          assertThat(link.erased()).isNotNull();
          assertThat(link.erased().side()).isNull();
        });
  }

  @Test
  void 같은_담당이_다시_돌리면_처음_결과이고_다른_담당은_ALREADY_ERASED() {
    UUID photo = photo();
    thirdParty.eraseAfterDeadline(photo, "sejin", TODAY.minusDays(10));

    EraseOutcome again = thirdParty.eraseAfterDeadline(photo, "sejin", TODAY.minusDays(10));

    assertThat(again.erased()).isTrue();
    assertThat(again.replayed()).isTrue();
    assertRejected(
        () -> thirdParty.eraseAfterDeadline(photo, "hyeseung", TODAY.minusDays(10)),
        ErrorCode.ALREADY_ERASED,
        null);
    assertThat(actionTypes(photo)).containsExactly("ERASE_PHOTO");
    assertThat(fileDeletes(photo)).hasSize(1);
    assertThat(notices("PHOTO_ERASED_ON_REQUEST")).hasSize(1);
  }

  @Test
  void 올린_측이_기한_안에_먼저_지웠으면_운영_명령은_ALREADY_ERASED() throws Exception {
    UUID photo = photo();
    mvc.perform(
            post("/api/photos/{id}/erase", photo)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "mine"))
        .andExpect(status().isOk());

    assertRejected(
        () -> thirdParty.eraseAfterDeadline(photo, "sejin", TODAY.minusDays(10)),
        ErrorCode.ALREADY_ERASED,
        null);
    assertThat(
            jdbc.queryForObject(
                "SELECT erase_reason FROM state.photo_visibility WHERE photo_id = ?",
                String.class,
                photo))
        .isEqualTo("PRIVACY");
  }

  @Test
  void PHO_7a_정산_완료된_호실에서도_지운다() {
    UUID photo = photo();
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    assertThat(thirdParty.eraseAfterDeadline(photo, "sejin", TODAY.minusDays(10)).erased())
        .isTrue();
    assertThat(erasedAt(photo)).isEqualTo(NOW);
  }

  @Test
  void PHO_7a_상대에게_보인_적_없는_사진도_지우고_올린_측에_알린다() {
    UUID photo = unreleased(photo());

    assertThat(thirdParty.eraseAfterDeadline(photo, "sejin", TODAY.minusDays(10)).erased())
        .isTrue();
    assertThat(notices("PHOTO_ERASED_ON_REQUEST")).hasSize(1);
  }

  @Test
  void 운영_명령도_없는_사진은_NOT_FOUND() {
    assertRejected(
        () -> thirdParty.eraseAfterDeadline(UUID.randomUUID(), "sejin", TODAY.minusDays(10)),
        ErrorCode.NOT_FOUND,
        null);
  }

  // ---- 도움 ----

  private UUID photo() {
    return existingPhoto(caseTarget(), PartySide.TENANT, NOW.minusSeconds(60), false);
  }

  private java.time.Instant erasedAt(UUID photo) {
    java.sql.Timestamp at =
        jdbc.queryForObject(
            "SELECT erased_at FROM state.photo_visibility WHERE photo_id = ?",
            java.sql.Timestamp.class,
            photo);
    return at == null ? null : at.toInstant();
  }

  private List<String> actionTypes(UUID photo) {
    return jdbc.queryForList(
        "SELECT type FROM record.action WHERE photo_id = ? ORDER BY room_seq", String.class, photo);
  }

  private List<String> fileDeletes(UUID photo) {
    return jdbc.queryForList(
        "SELECT o.payload::text FROM state.outbox o JOIN record.photo p"
            + " ON o.dedupe_key = 's3-delete:' || p.original_key"
            + " WHERE p.id = ? AND o.kind = 'S3_DELETE' AND o.status = 'PENDING'",
        String.class,
        photo);
  }

  private List<Map<String, Object>> notices(String topic) {
    return jdbc.queryForList(
        "SELECT member_id, target_kind, target_id FROM state.in_app_notification"
            + " WHERE room_record_id = ? AND topic = ?",
        room,
        topic);
  }
}
