package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import com.chilsuitjo.back.room.service.RoomAccessService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 개인정보 사진 지우기({@code POST /api/photos/{id}/erase}, 06 PHO-5a~d, 불변식 16, NOTI-7b). 실제 DB·메모리 S3·고정
 * 시계({@code NOW}).
 */
@AutoConfigureMockMvc
class PhotoEraseApiTest extends PhotoAttachTestSupport {

  @Autowired private MockMvc mvc;
  @Autowired private RoomAccessService access;

  @Test
  void PHO_5a_남이_올린_사진은_NOT_UPLOADER() throws Exception {
    UUID photo = photo();

    erase(photo, landlord, "theirs", null)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_UPLOADER"));

    assertNothingErased(photo);
  }

  @Test
  void PHO_5b_파일만_지워지고_카드와_지문값은_남는다() throws Exception {
    UUID photo = photo();
    Map<String, Object> before = photoRow(photo);

    erase(photo, tenant, "erase", null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.photoId").value(photo.toString()))
        .andExpect(jsonPath("$.erasedAt").value(NOW.toString()))
        .andExpect(jsonPath("$.redactedPhotoId").doesNotExist());

    assertThat(photoRow(photo)).isEqualTo(before);
    Map<String, Object> visibility =
        jdbc.queryForMap(
            "SELECT erased_at, erase_reason FROM state.photo_visibility WHERE photo_id = ?", photo);
    assertThat(instant(visibility.get("erased_at"))).isEqualTo(NOW);
    assertThat(visibility.get("erase_reason")).isEqualTo("PRIVACY");
    assertThat(fileDeletes(photo))
        .containsExactly(
            "{\"thumbKey\": \""
                + before.get("thumb_key")
                + "\", \"originalKey\": \""
                + before.get("original_key")
                + "\"}");
    assertThat(actionTypes(photo)).containsExactly("ERASE_PHOTO");

    mvc.perform(viewUrls(landlord, photo))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].url").doesNotExist())
        .andExpect(jsonPath("$.items[0].erased.side").value("TENANT"))
        .andExpect(jsonPath("$.items[0].erased.reason").value("PRIVACY"));
    PhotoCard card = myCards().getFirst();
    assertThat(card.erased()).isNotNull();
    assertThat(card.availableActions()).isEmpty();
    assertThat(photos.linkPhotos(room, List.of(caseTarget())).get(caseTarget()))
        .singleElement()
        .satisfies(link -> assertThat(link.erased()).isNotNull());
  }

  @Test
  void 불변식_16_지운_사진은_다시_지우거나_바꿀_수_없다() throws Exception {
    UUID photo = photo();
    erase(photo, tenant, "first", null).andExpect(status().isOk());

    erase(photo, tenant, "second", null)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ALREADY_ERASED"));
    mvc.perform(
            post("/api/photos/{id}/hide-on-link", photo)
                .with(loginAs(tenant))
                .header("Idempotency-Key", "hide"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ALREADY_ERASED"));

    assertThat(actionTypes(photo)).containsExactly("ERASE_PHOTO");
  }

  @Test
  void 같은_키로_다시_오면_처음_응답을_그대로_준다() throws Exception {
    UUID photo = photo();
    String first =
        erase(photo, tenant, "same", null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    erase(photo, tenant, "same", null)
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(
            result -> assertThat(result.getResponse().getContentAsString()).isEqualTo(first));

    assertThat(actionTypes(photo)).hasSize(1);
    assertThat(fileDeletes(photo)).hasSize(1);
    assertThat(erasedNotifications())
        .singleElement()
        .satisfies(row -> assertThat(row.get("group_count")).isEqualTo(1));
  }

  @Test
  void PHO_5d_가린_사본은_원본_자리에_붙고_행동에_지문이_남는다() throws Exception {
    UUID photo = photo();
    Upload copy = upload();

    String body =
        erase(photo, tenant, "redact", copy.ticket())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.redactedPhotoId").isNotEmpty())
            .andReturn()
            .getResponse()
            .getContentAsString();
    UUID copyId = UUID.fromString(body.replaceAll(".*\"redactedPhotoId\":\"([^\"]+)\".*", "$1"));

    Map<String, Object> copyRow = photoRow(copyId);
    assertThat(copyRow.get("redacted_from_photo_id")).isEqualTo(photo);
    assertThat(copyRow.get("sort_order")).isEqualTo(photoRow(photo).get("sort_order"));
    assertThat(copyRow.get("upload_original_key")).isEqualTo(copy.pendingOriginal());
    assertThat(store.keys()).contains((String) copyRow.get("original_key"));
    assertThat(
            jdbc.queryForObject(
                "SELECT payload->'photos'->0->>'photoId' FROM record.action WHERE photo_id = ?",
                String.class,
                photo))
        .isEqualTo(copyId.toString());
    assertThat(myCards())
        .extracting(PhotoCard::id, PhotoCard::redactedFromPhotoId)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(photo, null),
            org.assertj.core.groups.Tuple.tuple(copyId, photo));
    mvc.perform(viewUrls(landlord, copyId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].url").isNotEmpty());
  }

  @Test
  void PHO_5d_사본_검사가_실패하면_원본도_지우지_않는다() throws Exception {
    UUID photo = photo();
    Upload gps = upload(TestJpegs.withGps(), TestJpegs.redrawn());

    erase(photo, tenant, "redact", gps.ticket())
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PHOTO_CHECK_FAILED"))
        .andExpect(jsonPath("$.photoIndex").value(0));

    assertNothingErased(photo);
    assertThat(photoRows()).hasSize(1);
    mvc.perform(viewUrls(landlord, photo))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].url").isNotEmpty());
  }

  @Test
  void PHO_5c_정산_완료된_호실에서도_가린_사본과_함께_지운다() throws Exception {
    UUID photo = photo();
    jdbc.update(
        "UPDATE state.room_record SET status = 'SETTLED', ended_at = CURRENT_TIMESTAMP,"
            + " settled_at = CURRENT_TIMESTAMP WHERE id = ?",
        room);

    erase(photo, tenant, "settled", upload().ticket())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.redactedPhotoId").isNotEmpty());
  }

  @Test
  void PHO_5c_합류_전_기록에서도_지운다() throws Exception {
    UUID photo = photo();
    UUID joinedInto = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '합친 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        joinedInto);
    jdbc.update(
        "UPDATE state.room_record SET joined_into_id = ?, joined_at = CURRENT_TIMESTAMP WHERE id = ?",
        joinedInto,
        room);

    erase(photo, tenant, "joined", null).andExpect(status().isOk());
  }

  @Test
  void PHO_5c_잠긴_점검의_부위_사진도_지운다() throws Exception {
    UUID inspection = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.inspection (id, room_record_id, kind, author_side, status, locked_at,
          lock_reason, created_at, version)
        VALUES (?, ?, 'MOVE_IN', 'TENANT', 'LOCKED', CURRENT_TIMESTAMP, 'ALL_RESOLVED',
          CURRENT_TIMESTAMP, 0)
        """,
        inspection,
        room);
    UUID photo = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO record.photo (id, room_record_id, inspection_id, room_part_id, stage,"
            + " uploaded_by_side, original_key, thumb_key, original_sha256, thumb_sha256,"
            + " size_bytes, sort_order, created_at)"
            + " VALUES (?, ?, ?, ?, 'MOVE_IN', 'TENANT', ?, ?, ?, ?, 1, 0, ?)",
        photo,
        room,
        inspection,
        part,
        "photos/" + room + "/" + photo + "/original.jpg",
        "photos/" + room + "/" + photo + "/thumb.jpg",
        "0".repeat(64),
        "0".repeat(64),
        Timestamp.from(NOW.minusSeconds(60)));
    jdbc.update(
        "INSERT INTO state.photo_visibility (photo_id, room_record_id, released_at, created_at,"
            + " version) VALUES (?, ?, ?, ?, 0)",
        photo,
        room,
        Timestamp.from(NOW.minusSeconds(60)),
        Timestamp.from(NOW.minusSeconds(60)));

    erase(photo, tenant, "locked", null).andExpect(status().isOk());

    assertThat(fileDeletes(photo)).hasSize(1);
  }

  @Test
  void 공유를_그만둔_동안에도_내_사진을_지우고_상대에게_알리지_않는다() throws Exception {
    UUID photo = photo();
    jdbc.update(
        "UPDATE state.party SET status = 'SHARING_STOPPED', sharing_stopped_at = ?"
            + " WHERE room_record_id = ? AND member_id = ?",
        Timestamp.from(NOW.minusSeconds(30)),
        room,
        tenant);

    erase(photo, tenant, "stopped", null).andExpect(status().isOk());

    assertThat(erasedNotifications()).isEmpty();
  }

  @Test
  void NOTI_7b_같은_날_두_장을_지우면_상대_알림은_한_줄에_2() throws Exception {
    erase(photo(), tenant, "one", null).andExpect(status().isOk());
    erase(photo(), tenant, "two", null).andExpect(status().isOk());

    assertThat(erasedNotifications())
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("member_id")).isEqualTo(landlord);
          assertThat(row.get("group_count")).isEqualTo(2);
          assertThat(row.get("target_kind")).isNull();
        });
  }

  @Test
  void 상대에게_보인_적_없는_사진은_알리지_않는다() throws Exception {
    UUID photo = unreleased(photo());

    erase(photo, tenant, "draft", null).andExpect(status().isOk());

    assertThat(erasedNotifications()).isEmpty();
  }

  @Test
  void PHO_5d_공개_전_사진의_가린_사본은_확인_요청_때_함께_보인다() throws Exception {
    UUID photo = unreleased(photo());

    String body =
        erase(photo, tenant, "draft-redact", upload().ticket())
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    UUID copyId = UUID.fromString(body.replaceAll(".*\"redactedPhotoId\":\"([^\"]+)\".*", "$1"));

    assertThat(releasedAt(copyId)).isNull();
    mvc.perform(viewUrls(landlord, copyId))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    mvc.perform(viewUrls(tenant, copyId)).andExpect(status().isOk());

    transaction.executeWithoutResult(status -> photos.release(room, List.of(caseTarget()), NOW));

    assertThat(releasedAt(copyId)).isEqualTo(NOW);
    mvc.perform(viewUrls(landlord, copyId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].url").isNotEmpty());
  }

  @Test
  void 빈_사본_표는_VALIDATION_FAILED() throws Exception {
    UUID photo = photo();

    erase(photo, tenant, "blank", "")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertNothingErased(photo);
  }

  @Test
  void 없는_사진은_NOT_FOUND() throws Exception {
    erase(UUID.randomUUID(), tenant, "none", null).andExpect(status().isNotFound());
  }

  // ---- 도움 ----

  private UUID photo() {
    return existingPhoto(caseTarget(), PartySide.TENANT, NOW.minusSeconds(60), false);
  }

  private ResultActions erase(UUID photo, UUID member, String key, String redactedUpload)
      throws Exception {
    var request =
        post("/api/photos/{id}/erase", photo).with(loginAs(member)).header("Idempotency-Key", key);
    if (redactedUpload != null) {
      request
          .contentType(MediaType.APPLICATION_JSON)
          .content("{\"redactedUpload\":\"" + redactedUpload + "\"}");
    }
    return mvc.perform(request);
  }

  private MockHttpServletRequestBuilder viewUrls(UUID member, UUID photo) {
    return post("/api/photos/view-urls")
        .with(loginAs(member))
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"photoIds\":[\"" + photo + "\"],\"variant\":\"THUMB\"}");
  }

  private List<PhotoCard> myCards() {
    return photos.cards(access.require(room, tenant), List.of(caseTarget())).get(caseTarget());
  }

  private Instant releasedAt(UUID photo) {
    Timestamp at =
        jdbc.queryForObject(
            "SELECT released_at FROM state.photo_visibility WHERE photo_id = ?",
            Timestamp.class,
            photo);
    return at == null ? null : at.toInstant();
  }

  private void assertNothingErased(UUID photo) {
    assertThat(
            jdbc.queryForObject(
                "SELECT erased_at FROM state.photo_visibility WHERE photo_id = ?",
                Timestamp.class,
                photo))
        .isNull();
    assertThat(fileDeletes(photo)).isEmpty();
    assertThat(actionTypes(photo)).isEmpty();
    assertThat(erasedNotifications()).isEmpty();
  }

  private List<String> fileDeletes(UUID photo) {
    return jdbc.queryForList(
        "SELECT o.payload::text FROM state.outbox o JOIN record.photo p"
            + " ON o.dedupe_key = 's3-delete:' || p.original_key"
            + " WHERE p.id = ? AND o.kind = 'S3_DELETE' AND o.status = 'PENDING'",
        String.class,
        photo);
  }

  private List<String> actionTypes(UUID photo) {
    return jdbc.queryForList(
        "SELECT type FROM record.action WHERE photo_id = ? ORDER BY room_seq", String.class, photo);
  }

  private List<Map<String, Object>> erasedNotifications() {
    return jdbc.queryForList(
        "SELECT member_id, group_count, target_kind FROM state.in_app_notification"
            + " WHERE room_record_id = ? AND topic = 'PHOTO_ERASED'",
        room);
  }
}
