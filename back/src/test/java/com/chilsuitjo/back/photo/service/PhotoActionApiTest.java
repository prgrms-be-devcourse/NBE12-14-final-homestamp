package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.action.rule.ActionType;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import com.chilsuitjo.back.room.service.RoomAccessService;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@AutoConfigureMockMvc
class PhotoActionApiTest extends PhotoAttachTestSupport {

  @Autowired private MockMvc mvc;
  @Autowired private RoomAccessService access;
  @Autowired private PhotoActionService actions;

  @Test
  void 공통_변경_함수는_다른_사진_행동을_받지_않는다() {
    UUID photo = photo(PartySide.TENANT);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> actions.change(photo, tenant, "erase", ActionType.ERASE_PHOTO));
    assertThat(actionTypes(photo)).isEmpty();
  }

  @Test
  void PHO_3a_링크에서_숨겨도_상대_회원은_카드와_주소를_받는다() throws Exception {
    UUID photo = photo(PartySide.TENANT);
    change(photo, tenant, "hide-on-link", "hide")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.photoId").value(photo.toString()))
        .andExpect(jsonPath("$.hiddenOnLink").value(true));

    assertThat(photos.linkPhotos(room, List.of(caseTarget())).get(caseTarget())).isEmpty();
    var theirCard =
        photos
            .cards(access.require(room, landlord), List.of(caseTarget()))
            .get(caseTarget())
            .getFirst();
    assertThat(theirCard.id()).isEqualTo(photo);
    assertThat(theirCard.hiddenOnLink()).isTrue();
    assertThat(theirCard.availableActions()).isEmpty();
    mvc.perform(
            post("/api/photos/view-urls")
                .with(loginAs(landlord))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"photoIds\":[\"" + photo + "\"],\"variant\":\"THUMB\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].url").isNotEmpty());

    change(photo, tenant, "show-on-link", "show")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.hiddenOnLink").value(false));
    assertThat(photos.linkPhotos(room, List.of(caseTarget())).get(caseTarget())).hasSize(1);
    assertThat(actionTypes(photo)).containsExactly("HIDE_PHOTO", "SHOW_PHOTO");
  }

  @Test
  void PHO_9_표시와_해제가_독립적으로_반영되고_같은_키는_알림을_또_보내지_않는다() throws Exception {
    UUID photo = photo(PartySide.TENANT);
    change(photo, tenant, "mark-wrong", "mark")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.markedWrongAt").value(NOW.toString()));
    change(photo, tenant, "mark-wrong", "mark")
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"));
    change(photo, tenant, "mark-wrong", "new-mark")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    var ownerCard =
        photos.cards(tenantAccess(), List.of(caseTarget())).get(caseTarget()).getFirst();
    assertThat(ownerCard.availableActions())
        .containsExactly("hide-on-link", "unmark-wrong", "erase");
    assertThat(ownerCard.markedWrongAt()).isEqualTo(NOW);
    assertThat(
            photos
                .cards(access.require(room, landlord), List.of(caseTarget()))
                .get(caseTarget())
                .getFirst()
                .markedWrongAt())
        .isEqualTo(NOW);

    change(photo, tenant, "hide-on-link", "hide")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.markedWrongAt").value(NOW.toString()));
    change(photo, tenant, "unmark-wrong", "unmark")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.hiddenOnLink").value(true))
        .andExpect(jsonPath("$.markedWrongAt").doesNotExist());
    change(photo, tenant, "mark-wrong", "mark")
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.markedWrongAt").doesNotExist());
    change(photo, tenant, "show-on-link", "mark")
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

    assertThat(actionTypes(photo))
        .containsExactly("MARK_PHOTO_WRONG", "HIDE_PHOTO", "UNMARK_PHOTO_WRONG");
    assertThat(stored())
        .singleElement()
        .satisfies(info -> {
          assertThat(info.recipientMemberId()).isEqualTo(landlord);
          assertThat(info.topic()).isEqualTo(InAppTopic.PHOTO_MARKED_WRONG);
          assertThat(info.target()).isEqualTo(RequestTarget.of(TargetKind.PHOTO, photo));
        });
  }

  @ParameterizedTest
  @ValueSource(strings = {"hide-on-link", "show-on-link", "mark-wrong", "unmark-wrong"})
  void 올리지_않은_회원만_접근_가능한_사진에는_NOT_UPLOADER를_받는다(String path) throws Exception {
    UUID photo = photo(PartySide.TENANT);
    change(photo, landlord, path, "other")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_UPLOADER"));
    change(photo, UUID.randomUUID(), path, "outsider")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    assertThat(actionTypes(photo)).isEmpty();
  }

  @Test
  void 작성_중_사진은_상대에게_존재나_표시_알림이_드러나지_않는다() throws Exception {
    UUID photo = unreleased(photo(PartySide.TENANT));
    change(photo, landlord, "mark-wrong", "other").andExpect(status().isNotFound());
    change(photo, tenant, "mark-wrong", "mine").andExpect(status().isOk());
    assertThat(stored()).isEmpty();
  }

  @Test
  void 상대가_공유를_그만둔_뒤_붙인_표시는_알림에_나오지_않는다() throws Exception {
    UUID photo = photo(PartySide.TENANT);
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND member_id = ?",
        Timestamp.from(NOW.minusSeconds(30)),
        room,
        landlord);

    change(photo, tenant, "mark-wrong", "mine").andExpect(status().isOk());
    assertThat(
            photos
                .cards(access.require(room, landlord), List.of(caseTarget()))
                .get(caseTarget())
                .getFirst()
                .markedWrongAt())
        .isNull();
    assertThat(stored()).isEmpty();
  }

  @Test
  void 정산_완료된_호실과_지운_사진은_상태를_바꾸지_못한다() throws Exception {
    UUID erased = existingPhoto(caseTarget(), PartySide.TENANT, NOW.minusSeconds(10), true);
    change(erased, tenant, "hide-on-link", "erase-hide")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ALREADY_ERASED"));
    UUID photo = photo(PartySide.TENANT);
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);
    change(photo, tenant, "mark-wrong", "settled")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SETTLED"));
    // 정산 완료 뒤 사진 행동은 지우기만(decisions 2026-11-17), 지운 사진은 버튼이 없다
    assertThat(photos.cards(access.require(room, tenant), List.of(caseTarget())).get(caseTarget()))
        .allSatisfy(card ->
            assertThat(card.availableActions())
                .isEqualTo(card.id().equals(erased) ? List.of() : List.of("erase")));
    assertThat(actionTypes(photo)).isEmpty();
    assertThat(actionTypes(erased)).isEmpty();
  }

  private UUID photo(PartySide side) {
    return existingPhoto(caseTarget(), side, NOW.minusSeconds(60), false);
  }

  private ResultActions change(UUID photo, UUID member, String path, String key) throws Exception {
    return mvc.perform(
        post("/api/photos/{id}/{action}", photo, path)
            .with(loginAs(member))
            .header("Idempotency-Key", key));
  }

  private List<String> actionTypes(UUID photo) {
    return jdbc.queryForList(
        "SELECT type FROM record.action WHERE photo_id = ? ORDER BY room_seq", String.class, photo);
  }

  /** 이 호실에 저장된 서비스 안 알림({@code state.in_app_notification}, 저장 순서). */
  private List<InfoCommand> stored() {
    return jdbc.query(
        "SELECT member_id, topic, target_kind, target_id FROM state.in_app_notification"
            + " WHERE room_record_id = ? ORDER BY created_at, id",
        (rs, i) ->
            new InfoCommand(
                rs.getObject("member_id", UUID.class),
                room,
                InAppTopic.valueOf(rs.getString("topic")),
                RequestTarget.of(
                    TargetKind.valueOf(rs.getString("target_kind")),
                    rs.getObject("target_id", UUID.class))),
        room);
  }
}
