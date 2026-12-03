package com.chilsuitjo.back.room.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static com.chilsuitjo.back.room.ShareConsentTestVersion.CURRENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.error.ErrorCode;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.room.ShareConsentTestVersion;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 06 4-3 {@code POST /api/rooms/{id}/invite}(ROOM-4a·4c, CONS-2b). 보안 설정·pipeline·실제 초대 링크
 * 발급({@code InviteLinkService})·아웃박스·점검 확인 요청 잇기({@code InviteRequestLinker}, 실제 {@code
 * JpaInspectionsAwaitingConfirm}과 DB {@code WaitService})까지 띄워 부른다. 링크는 pipeline {@code save} 안에서만
 * 만들 수 있어서 실제 구현으로 확인한다(#236).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoomInviteApiTest {

  /** {@code InvitationApiTest}와 같은 법정동(시·도 97). */
  private static final String REGION = "9799999901";

  /** 지금 판({@code terms.version.share-consent})이 아닌 바로 앞 판. 배포 전 화면이 보낸 옛 판과 같다. */
  private static final String STALE_VERSION = ShareConsentTestVersion.PREVIOUS;

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PhoneHmacs phoneHmacs;

  private UUID me;
  private String myPhone;
  private String phone;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '초대시', '초대구', '초대동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    myPhone = newPhone();
    me = member(myPhone);
    phone = newPhone();
  }

  @Test
  void 동의하고_초대하면_동의_초대_자리_링크_문자가_함께_남는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);

    invite(room, me, key(), body(dashed(phone), CURRENT, null))
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist("Idempotent-Replayed"))
        .andExpect(jsonPath("$.partyId").value(counterpart.toString()))
        .andExpect(jsonPath("$.status").value("INVITED"));

    List<Map<String, Object>> actions = actions(room);
    assertThat(actions)
        .extracting(row -> row.get("type"))
        .containsExactly("SHARE_CONSENT", "INVITE");
    assertThat(actions.get(0).get("consent_version")).isEqualTo(CURRENT);
    assertThat(actions.get(1).get("party_id")).isEqualTo(counterpart);
    // 번호는 행동 기록에 남기지 않는다(05 action.payload "이름·번호 금지")
    assertThat(actions)
        .allSatisfy(row -> assertThat(String.valueOf(row.get("payload"))).doesNotContain(phone));

    Map<String, Object> party =
        jdbc.queryForMap("SELECT * FROM state.party WHERE id = ?", counterpart);
    assertThat(party.get("status")).isEqualTo("INVITED");
    assertThat(party.get("invite_phone")).isEqualTo(phone);

    Map<String, Object> link =
        jdbc.queryForMap("SELECT * FROM state.link WHERE room_record_id = ?", room);
    assertThat(link.get("kind")).isEqualTo("INVITE");
    assertThat(link.get("party_id")).isEqualTo(counterpart);
    assertThat(link.get("inspection_id")).isNull();
    assertThat(link.get("issued_by_member_id")).isEqualTo(me);

    Map<String, Object> notice =
        jdbc.queryForMap("SELECT * FROM state.notice WHERE room_record_id = ?", room);
    assertThat(notice.get("kind")).isEqualTo("INVITE");
    assertThat(notice.get("channel")).isEqualTo("SMS");
    assertThat(notice.get("link_id")).isEqualTo(link.get("id"));
    assertThat(notice.get("recipient_party_id")).isEqualTo(counterpart);
    assertThat(outboxCount(notice.get("id"))).isEqualTo(1);
  }

  @Test
  void 번호만_있는_자리도_초대한다() throws Exception {
    UUID room = room("LIVING", "LANDLORD");
    seat(room, "LANDLORD", me, "CONNECTED", null);
    UUID counterpart = seat(room, "TENANT", null, "NUMBER_ONLY", newPhone());

    invite(room, me, key(), body(phone, CURRENT, null))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.partyId").value(counterpart.toString()));

    assertThat(
            jdbc.queryForObject(
                "SELECT invite_phone FROM state.party WHERE id = ?", String.class, counterpart))
        .isEqualTo(phone);
  }

  @Test
  void 같은_키로_다시_오면_처음_결과를_돌려주고_더_남기지_않는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);
    String key = key();
    invite(room, me, key, body(phone, CURRENT, null)).andExpect(status().isOk());

    invite(room, me, key, body(phone, CURRENT, null))
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.partyId").value(counterpart.toString()))
        .andExpect(jsonPath("$.status").value("INVITED"));

    assertThat(actions(room)).hasSize(2);
    assertThat(count("state.link", room)).isEqualTo(1);
    assertThat(count("state.notice", room)).isEqualTo(1);
  }

  @Test
  void 점검_기록_링크면_그_점검으로_링크를_만든다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    seat(room, "LANDLORD", null, "EMPTY", null);
    UUID inspection = inspection(room);

    invite(
            room,
            me,
            key(),
            body(phone, CURRENT, Map.of("kind", "INSPECTION", "id", inspection.toString())))
        .andExpect(status().isOk());

    UUID link =
        jdbc.queryForObject(
            "SELECT id FROM state.link WHERE room_record_id = ? AND inspection_id = ?",
            UUID.class,
            room,
            inspection);
    assertThat(count("state.link", room)).isEqualTo(1);

    // 확인 요청 상태 점검이라 확인 요청이 열리고(쓴 측 = 기준 측), 아직 기다리지 않는다(첫 전달 전, #302)
    List<Map<String, Object>> requests = requests(room);
    assertThat(requests).hasSize(1);
    assertThat(requests.get(0))
        .containsEntry("kind", "INSPECTION_CONFIRM")
        .containsEntry("inspection_id", inspection)
        .containsEntry("requested_by_side", "TENANT")
        .containsEntry("status", "WAITING");
    assertThat(requests.get(0).get("first_notified_at")).isNull();

    // 같은 점검 초대라 초대 문자 한 통이 그 요청의 통지가 된다(같은 주소의 문자가 두 통 가지 않음, #399)
    List<Map<String, Object>> notices = notices(room);
    assertThat(notices).hasSize(1);
    assertThat(notices.get(0))
        .containsEntry("kind", "INVITE")
        .containsEntry("response_request_id", requests.get(0).get("id"))
        .containsEntry("link_id", link);
  }

  @Test
  void 호실_초대인데_확인_요청_점검이_있으면_그_점검_링크로_요청_통지를_따로_넣는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);
    UUID inspection = inspection(room);

    invite(room, me, key(), body(phone, CURRENT, null)).andExpect(status().isOk());

    UUID roomLink =
        jdbc.queryForObject(
            "SELECT id FROM state.link WHERE room_record_id = ? AND inspection_id IS NULL",
            UUID.class,
            room);
    UUID inspectionLink =
        jdbc.queryForObject(
            "SELECT id FROM state.link WHERE room_record_id = ? AND inspection_id = ?",
            UUID.class,
            room,
            inspection);
    UUID request = (UUID) requests(room).get(0).get("id");
    assertThat(notices(room))
        .extracting(n -> List.of(n.get("kind"), String.valueOf(n.get("response_request_id"))))
        .containsExactlyInAnyOrder(
            List.of("INVITE", "null"), List.of("REQUEST", request.toString()));
    assertThat(notices(room))
        .extracting(n -> n.get("link_id"))
        .containsExactlyInAnyOrder(roomLink, inspectionLink);
    assertThat(notices(room))
        .allSatisfy(n -> assertThat(n).containsEntry("recipient_party_id", counterpart));
  }

  // ---- 초대 뒤 새 기록(03 3장 "(자동) 초대 뒤 새 기록", 03 1-4 "연결 전 상대" ①, v0.3 QA D-1) ----

  @Test
  void 초대한_뒤_새로_등록한_하자는_그_수리_건_링크로_요청_통지를_넣고_닿기_전에는_기다리지_않는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);
    invite(room, me, key(), body(phone, CURRENT, null)).andExpect(status().isOk());

    UUID caseId = registerDefect(room);

    Map<String, Object> request =
        jdbc.queryForMap(
            "SELECT id, status, first_notified_at FROM state.response_request"
                + " WHERE repair_case_id = ? AND kind = 'DEFECT_CONFIRM'",
            caseId);
    assertThat(request).containsEntry("status", "WAITING").containsEntry("first_notified_at", null);
    Map<String, Object> caseLink =
        jdbc.queryForMap(
            "SELECT id, kind, party_id, issued_by_member_id FROM state.link WHERE repair_case_id = ?",
            caseId);
    assertThat(caseLink)
        .containsEntry("kind", "INVITE")
        .containsEntry("party_id", counterpart)
        .containsEntry("issued_by_member_id", me);
    List<Map<String, Object>> requestNotices =
        jdbc.queryForList(
            "SELECT id, kind, channel, link_id, recipient_party_id FROM state.notice"
                + " WHERE response_request_id = ?",
            request.get("id"));
    assertThat(requestNotices)
        .singleElement()
        .satisfies(n -> {
          assertThat(n)
              .containsEntry("kind", "REQUEST")
              .containsEntry("channel", "SMS")
              .containsEntry("link_id", caseLink.get("id"))
              .containsEntry("recipient_party_id", counterpart);
          assertThat(outboxCount(n.get("id"))).isEqualTo(1);
        });
    // 초대 문자는 그대로 한 통이다(새 기록 통지가 초대를 다시 보내지 않음)
    assertThat(notices(room)).extracting(n -> n.get("kind")).containsExactly("INVITE", "REQUEST");
  }

  @Test
  void 초대_전에_등록한_하자는_초대할_때_요청_통지가_한_번만_들어간다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    seat(room, "LANDLORD", null, "EMPTY", null);
    UUID caseId = registerDefect(room);

    invite(room, me, key(), body(phone, CURRENT, null)).andExpect(status().isOk());

    // 초대 경로(InviteRequestLinker)만 통지하고 새 기록 경로가 같은 요청에 문자를 더 넣지 않는다
    List<Map<String, Object>> requestNotices =
        jdbc.queryForList(
            "SELECT n.id FROM state.notice n JOIN state.response_request r"
                + " ON r.id = n.response_request_id"
                + " WHERE r.repair_case_id = ? AND r.kind = 'DEFECT_CONFIRM'",
            caseId);
    assertThat(requestNotices).hasSize(1);
    assertThat(notices(room)).extracting(n -> n.get("kind")).containsOnly("INVITE", "REQUEST");
    assertThat(notices(room)).filteredOn(n -> "INVITE".equals(n.get("kind"))).hasSize(1);
  }

  @Test
  void 번호를_고쳐_다시_초대한_뒤_새_하자는_무효가_아닌_새_링크로_한_통만_통지한다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);
    invite(room, me, key(), body(phone, CURRENT, null)).andExpect(status().isOk());
    mvc.perform(
            post("/api/rooms/{id}/counterpart-phone", room)
                .with(loginAs(me))
                .header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"phone\":\""
                        + dashed(newPhone())
                        + "\",\"consentVersion\":\""
                        + CURRENT
                        + "\"}"))
        .andExpect(status().isOk());

    UUID caseId = registerDefect(room);

    // 옛 초대 링크는 무효(REINVITED)이고 새 초대 링크가 유효하니 새 하자 통지가 들어간다
    List<Map<String, Object>> requestNotices =
        jdbc.queryForList(
            "SELECT n.link_id, l.repair_case_id, l.invalidated_at, n.recipient_party_id"
                + " FROM state.notice n JOIN state.response_request r ON r.id = n.response_request_id"
                + " JOIN state.link l ON l.id = n.link_id"
                + " WHERE r.repair_case_id = ? AND r.kind = 'DEFECT_CONFIRM'",
            caseId);
    assertThat(requestNotices)
        .singleElement()
        .satisfies(n -> {
          assertThat(n.get("repair_case_id")).isEqualTo(caseId);
          assertThat(n.get("invalidated_at")).isNull();
          assertThat(n.get("recipient_party_id")).isEqualTo(counterpart);
        });
  }

  @Test
  void 초대한_상대가_문자를_그만_받았거나_초대_링크가_무효면_새_하자에_통지를_넣지_않는다() throws Exception {
    UUID optedOut = room("LIVING", "TENANT");
    seat(optedOut, "TENANT", me, "CONNECTED", null);
    UUID optedOutSeat = seat(optedOut, "LANDLORD", null, "EMPTY", null);
    invite(optedOut, me, key(), body(phone, CURRENT, null)).andExpect(status().isOk());
    // 링크에서 문자 그만 받기를 하면 초대 번호가 빈다(03 K, JpaCounterpartReader optedOut)
    jdbc.update("UPDATE state.party SET invite_phone = NULL WHERE id = ?", optedOutSeat);

    UUID invalid = room("LIVING", "TENANT");
    seat(invalid, "TENANT", me, "CONNECTED", null);
    seat(invalid, "LANDLORD", null, "EMPTY", null);
    invite(invalid, me, key(), body(newPhone(), CURRENT, null)).andExpect(status().isOk());
    // 번호 고치기 저장 안처럼 옛 초대 링크만 무효이고 새 초대 문자가 아직 없는 때. 그 저장의 초대 경로가 통지를 맡는다
    jdbc.update(
        "UPDATE state.link SET invalidated_at = CURRENT_TIMESTAMP, invalidated_reason = 'REINVITED'"
            + " WHERE room_record_id = ?",
        invalid);

    registerDefect(optedOut);
    registerDefect(invalid);

    assertThat(notices(optedOut)).extracting(n -> n.get("kind")).containsExactly("INVITE");
    assertThat(notices(invalid)).extracting(n -> n.get("kind")).containsExactly("INVITE");
  }

  @Test
  void 작성_중인_점검은_확인_요청을_열지_않는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    seat(room, "LANDLORD", null, "EMPTY", null);
    inspection(room, "MOVE_IN", "DRAFT");

    invite(room, me, key(), body(phone, CURRENT, null)).andExpect(status().isOk());

    assertThat(requests(room)).isEmpty();
    assertThat(notices(room))
        .singleElement()
        .satisfies(n -> {
          assertThat(n).containsEntry("kind", "INVITE");
          assertThat(n.get("response_request_id")).isNull();
        });
  }

  @Test
  void 번호만_자리는_번호를_비워_보내면_저장한_번호로_초대한다() throws Exception {
    UUID room = room("LIVING", "LANDLORD");
    seat(room, "LANDLORD", me, "CONNECTED", null);
    UUID counterpart = seat(room, "TENANT", null, "NUMBER_ONLY", phone);

    invite(room, me, key(), body(null, CURRENT, null))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("INVITED"));

    assertThat(
            jdbc.queryForObject(
                "SELECT invite_phone FROM state.party WHERE id = ?", String.class, counterpart))
        .isEqualTo(phone);
    assertThat(notices(room))
        .singleElement()
        .satisfies(n -> assertThat(n).containsEntry("kind", "INVITE"));
  }

  @Test
  void 비어_있음_자리에_번호가_없으면_VALIDATION_FAILED이고_아무것도_남지_않는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);

    invite(room, me, key(), body(" ", CURRENT, null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(ErrorCode.VALIDATION_FAILED.name()));

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 초대됨_자리에_번호_없이_보내면_번호보다_자리_상태가_먼저_INVALID_STATE다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    seat(room, "LANDLORD", null, "INVITED", phone);

    invite(room, me, key(), body(null, CURRENT, null))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));
  }

  @Test
  void 저장한_번호가_내_인증_번호면_SELF_INVITE다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "NUMBER_ONLY", myPhone);

    invite(room, me, key(), body(null, CURRENT, null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(ErrorCode.SELF_INVITE.name()));

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 다른_호실의_점검이면_NOT_FOUND이고_아무것도_남지_않는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);
    UUID other = room("LIVING", "TENANT");
    UUID otherInspection = inspection(other);

    invite(
            room,
            me,
            key(),
            body(phone, CURRENT, Map.of("kind", "INSPECTION", "id", otherInspection.toString())))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(ErrorCode.NOT_FOUND.name()));

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 점검이_아닌_기록이면_VALIDATION_FAILED다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);

    invite(
            room,
            me,
            key(),
            body(phone, CURRENT, Map.of("kind", "REPAIR_CASE", "id", UUID.randomUUID().toString())))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(ErrorCode.VALIDATION_FAILED.name()));

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 내_인증_번호면_SELF_INVITE이고_아무것도_남지_않는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);

    invite(room, me, key(), body(dashed(myPhone), CURRENT, null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(ErrorCode.SELF_INVITE.name()));

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 수신_거부한_번호면_PHONE_OPTED_OUT이고_아무것도_남지_않는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "NUMBER_ONLY", phone);
    // 실제 SmsOptOuts(JpaSmsOptOuts)가 읽는 행. 형식만 다른 번호(하이픈)로 보내도 같은 번호로 본다
    String hmac = phoneHmacs.phoneHmac(phone);
    jdbc.update("INSERT INTO state.sms_opt_out (phone_hmac, created_at) VALUES (?, now())", hmac);
    try {
      invite(room, me, key(), body(dashed(phone), CURRENT, null))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value(ErrorCode.PHONE_OPTED_OUT.name()));

      assertNothingSaved(room, counterpart);
      assertThat(
              jdbc.queryForObject(
                  "SELECT invite_phone FROM state.party WHERE id = ?", String.class, counterpart))
          .isEqualTo(phone);
    } finally {
      jdbc.update("DELETE FROM state.sms_opt_out WHERE phone_hmac = ?", hmac);
    }
  }

  @Test
  void 동의_문구_판이_없으면_CONSENT_REQUIRED다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);

    invite(room, me, key(), body(phone, " ", null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(ErrorCode.CONSENT_REQUIRED.name()));

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 동의_문구_판이_지금_판이_아니면_VERSION_CONFLICT이고_아무것도_남지_않는다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);

    invite(room, me, key(), body(phone, STALE_VERSION, null))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.VERSION_CONFLICT.name()));

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 옛_판은_입력_검사와_당사자_확인_뒤_호실_단위_거절과_자리_규칙보다_먼저다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);
    // 입력 검사(번호 모양)가 먼저
    invite(room, me, key(), body("12345", STALE_VERSION, null))
        .andExpect(jsonPath("$.code").value(ErrorCode.VALIDATION_FAILED.name()));
    // 당사자 확인(잠금)이 먼저: 남의 호실에는 판이 맞는지 알려 주지 않는다
    invite(room, member(newPhone()), key(), body(phone, STALE_VERSION, null))
        .andExpect(jsonPath("$.code").value(ErrorCode.NOT_FOUND.name()));
    // 자리 규칙(내 인증 번호)보다 먼저
    invite(room, me, key(), body(myPhone, STALE_VERSION, null))
        .andExpect(jsonPath("$.code").value(ErrorCode.VERSION_CONFLICT.name()));
    assertNothingSaved(room, counterpart);

    // 호실 단위 거절(정산 완료)보다 먼저
    UUID settled = room("SETTLED", "TENANT");
    seat(settled, "TENANT", me, "CONNECTED", null);
    UUID settledSeat = seat(settled, "LANDLORD", null, "EMPTY", null);
    invite(settled, me, key(), body(phone, STALE_VERSION, null))
        .andExpect(jsonPath("$.code").value(ErrorCode.VERSION_CONFLICT.name()));
    assertNothingSaved(settled, settledSeat);
  }

  @Test
  void 같은_키의_재생은_문구_판을_다시_보지_않고_처음_결과를_돌려준다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);
    String key = key();
    invite(room, me, key, body(phone, CURRENT, null)).andExpect(status().isOk());

    // 처음 요청 뒤 판이 바뀐 것과 같다: 처음 실행 검사는 재생에서 부르지 않는다
    invite(room, me, key, body(phone, STALE_VERSION, null))
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.partyId").value(counterpart.toString()));

    List<Map<String, Object>> actions = actions(room);
    assertThat(actions).hasSize(2);
    assertThat(actions.get(0).get("consent_version")).isEqualTo(CURRENT);
  }

  @Test
  void 휴대폰_번호_모양이_아니면_VALIDATION_FAILED다() throws Exception {
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", me, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);

    invite(room, me, key(), body("02-123-4567", CURRENT, null))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(ErrorCode.VALIDATION_FAILED.name()));

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 호실을_만들지_않은_측이면_INVALID_STATE다() throws Exception {
    UUID creator = member(newPhone());
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", creator, "CONNECTED", null);
    UUID mine = seat(room, "LANDLORD", me, "CONNECTED", null);

    invite(room, me, key(), body(phone, CURRENT, null))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

    assertNothingSaved(room, mine);
  }

  @Test
  void 이미_초대했거나_연결됐으면_INVALID_STATE다() throws Exception {
    for (String seatStatus : new String[] {"INVITED", "CONNECTED", "REJECTED"}) {
      UUID room = room("LIVING", "TENANT");
      seat(room, "TENANT", me, "CONNECTED", null);
      UUID counterpart =
          seat(
              room,
              "LANDLORD",
              seatStatus.equals("CONNECTED") ? member(newPhone()) : null,
              seatStatus,
              null);

      invite(room, me, key(), body(phone, CURRENT, null))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));

      assertThat(actions(room)).as(seatStatus).isEmpty();
      assertThat(count("state.link", room)).as(seatStatus).isZero();
      assertThat(
              jdbc.queryForObject(
                  "SELECT status FROM state.party WHERE id = ?", String.class, counterpart))
          .isEqualTo(seatStatus);
    }
  }

  @Test
  void 거주_종료_뒤에는_INVALID_STATE_정산_완료_뒤에는_SETTLED다() throws Exception {
    UUID ended = room("ENDED", "TENANT");
    seat(ended, "TENANT", me, "CONNECTED", null);
    UUID endedSeat = seat(ended, "LANDLORD", null, "EMPTY", null);
    UUID settled = room("SETTLED", "TENANT");
    seat(settled, "TENANT", me, "CONNECTED", null);
    UUID settledSeat = seat(settled, "LANDLORD", null, "EMPTY", null);

    invite(ended, me, key(), body(phone, CURRENT, null))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value(ErrorCode.INVALID_STATE.name()));
    invite(settled, me, key(), body(phone, CURRENT, null))
        .andExpect(jsonPath("$.code").value(ErrorCode.SETTLED.name()));

    assertNothingSaved(ended, endedSeat);
    assertNothingSaved(settled, settledSeat);
  }

  @Test
  void 당사자가_아니면_NOT_FOUND다() throws Exception {
    UUID owner = member(newPhone());
    UUID room = room("LIVING", "TENANT");
    seat(room, "TENANT", owner, "CONNECTED", null);
    UUID counterpart = seat(room, "LANDLORD", null, "EMPTY", null);

    invite(room, me, key(), body(phone, CURRENT, null))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value(ErrorCode.NOT_FOUND.name()));
    invite(UUID.randomUUID(), me, key(), body(phone, CURRENT, null))
        .andExpect(status().isNotFound());

    assertNothingSaved(room, counterpart);
  }

  @Test
  void 로그인하지_않으면_401이다() throws Exception {
    mvc.perform(
            post("/api/rooms/{id}/invite", UUID.randomUUID())
                .header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(phone, CURRENT, null)))
        .andExpect(status().isUnauthorized());
  }

  private ResultActions invite(UUID room, UUID memberId, String key, String body) throws Exception {
    return mvc.perform(
        post("/api/rooms/{id}/invite", room)
            .with(loginAs(memberId))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  /** 이 호실에 세입자(나)가 하자를 등록하고 수리 건 ID를 돌려준다. 사진은 필수라 표 하나를 넣는다(REP-1d). */
  private UUID registerDefect(UUID room) throws Exception {
    UUID part = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_part
          (id, room_record_id, template_id, zone, name, sort_order, created_at, version)
        SELECT ?, ?, t.id, t.zone, t.name, t.sort_order, CURRENT_TIMESTAMP, 0
        FROM state.part_template t WHERE t.zone = '방' AND t.name = '천장'
        """,
        part,
        room);
    String body =
        mvc.perform(
                post("/api/rooms/{id}/repair-cases", room)
                    .with(loginAs(me))
                    .header("Idempotency-Key", key())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"roomPartId\":\""
                            + part
                            + "\",\"title\":\"천장 누수\",\"uploadTickets\":[\""
                            + UUID.randomUUID()
                            + "\"]}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
  }

  private void assertNothingSaved(UUID room, UUID party) {
    assertThat(actions(room)).isEmpty();
    assertThat(count("state.link", room)).isZero();
    assertThat(count("state.notice", room)).isZero();
    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM state.party WHERE id = ?", party);
    assertThat(row.get("status")).isNotEqualTo("INVITED");
  }

  private List<Map<String, Object>> actions(UUID room) {
    return jdbc.queryForList(
        "SELECT type, party_id, payload, payload->>'consentVersion' AS consent_version"
            + " FROM record.action WHERE room_record_id = ? ORDER BY room_seq",
        room);
  }

  private int count(String table, UUID room) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE room_record_id = ?", Integer.class, room);
  }

  private int outboxCount(Object noticeId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM state.outbox WHERE dedupe_key = ?", Integer.class, "sms:" + noticeId);
  }

  private static String body(String phone, String consentVersion, Map<String, String> record) {
    String recordJson =
        record == null
            ? "null"
            : "{\"kind\":\"" + record.get("kind") + "\",\"id\":\"" + record.get("id") + "\"}";
    String phoneJson = phone == null ? "null" : "\"" + phone + "\"";
    return "{\"phone\":"
        + phoneJson
        + ",\"consentVersion\":\""
        + consentVersion
        + "\",\"record\":"
        + recordJson
        + "}";
  }

  private UUID room(String roomStatus, String createdBySide) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, ended_at, settled_at, created_at, version)
        VALUES (?, ?, '302호', ?, ?,
          CASE WHEN CAST(? AS varchar) = 'LIVING' THEN NULL ELSE CURRENT_TIMESTAMP END,
          CASE WHEN CAST(? AS varchar) = 'SETTLED' THEN CURRENT_TIMESTAMP ELSE NULL END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        REGION,
        roomStatus,
        createdBySide,
        roomStatus,
        roomStatus);
    return id;
  }

  private UUID seat(UUID room, String side, UUID memberId, String seatStatus, String invitePhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, invite_phone, status, connected_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) = 'CONNECTED' THEN CURRENT_TIMESTAMP ELSE NULL END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        room,
        side,
        memberId,
        invitePhone,
        seatStatus,
        seatStatus);
    return id;
  }

  /** 쓴 측 TENANT, 확인 요청 상태(항목 없음 = "하자 기록 없음" 확인을 기다림). */
  private UUID inspection(UUID room) {
    return inspection(room, "MOVE_IN", "REQUESTED");
  }

  private UUID inspection(UUID room, String kind, String inspectionStatus) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.inspection (id, room_record_id, kind, author_side, status, created_at, version)"
            + " VALUES (?, ?, ?, 'TENANT', ?, CURRENT_TIMESTAMP, 0)",
        id,
        room,
        kind,
        inspectionStatus);
    return id;
  }

  /** 그 호실의 통지(만든 순서). 종류·걸린 요청·링크·받는 자리. */
  private List<Map<String, Object>> notices(UUID room) {
    return jdbc.queryForList(
        "SELECT kind, response_request_id, link_id, recipient_party_id FROM state.notice"
            + " WHERE room_record_id = ? ORDER BY created_at, kind",
        room);
  }

  /** 그 호실의 응답 요청. 종류·대상·요청한 측·상태·첫 전달 시각. */
  private List<Map<String, Object>> requests(UUID room) {
    return jdbc.queryForList(
        "SELECT id, kind, inspection_id, requested_by_side, status, first_notified_at"
            + " FROM state.response_request WHERE room_record_id = ?",
        room);
  }

  private UUID member(String verifiedPhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.member (id, display_name, phone, phone_verified_at, status, created_at, version)
        VALUES (?, '김하늘', ?, CURRENT_TIMESTAMP, 'ACTIVE', CURRENT_TIMESTAMP, 0)
        """,
        id,
        verifiedPhone);
    return id;
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }

  /** 하이픈을 넣은 모양(010-1234-5678). 서버는 숫자만 남겨 저장한다. */
  private static String dashed(String digits) {
    return digits.substring(0, 3) + "-" + digits.substring(3, 7) + "-" + digits.substring(7);
  }

  /** 다른 테스트와 겹치지 않는 휴대폰 번호(숫자만). */
  private static String newPhone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
