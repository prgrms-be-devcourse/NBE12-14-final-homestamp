package com.chilsuitjo.back.room.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.notification.rule.InvitePhoneClearResult;
import com.chilsuitjo.back.notification.service.CounterpartReader;
import com.chilsuitjo.back.notification.service.InvitePhoneOptOuts;
import com.chilsuitjo.back.notification.service.PhoneHmacs;
import com.chilsuitjo.back.room.repository.PartyRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link JpaInvitePhoneOptOuts}가 #83 합의(7238461899·7239210425·7253627349)의 세 결과를 실제 DB와 실제 번호 HMAC
 * 구현으로 지키는지 본다. 자리 상태·초대 회차는 바꾸지 않고 번호만 비우는지도 본다. 번호는 임의라 다른 테스트와 겹치지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
class JpaInvitePhoneOptOutsTest {

  /** {@code JpaRecipientDirectoryTest}와 같은 법정동(시·도 97). */
  private static final String REGION = "9799999901";

  @Autowired private InvitePhoneOptOuts optOuts;
  @Autowired private PhoneHmacs phoneHmacs;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactions;
  @Autowired private CounterpartReader reader;
  @Autowired private PartyRepository parties;

  private UUID room;

  @BeforeEach
  void setUp() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, sigungu, dong) VALUES (?, '초대시', '초대구', '초대동')"
            + " ON CONFLICT DO NOTHING",
        REGION);
    room = room("LIVING", null);
  }

  @Test
  void 주입되는_구현은_room_실제_구현이다() {
    assertThat(optOuts).isInstanceOf(JpaInvitePhoneOptOuts.class);
  }

  @Test
  void 초대됨_자리의_번호가_같으면_CLEARED이고_상태와_초대_회차는_그대로다() {
    String phone = newPhone();
    seat(room, "TENANT", member(), "CONNECTED", null);
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);
    UUID inviteId = inviteId(party);

    assertThat(clear(room, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.CLEARED);

    assertThat(row(party))
        .containsEntry("status", "INVITED")
        .containsEntry("invite_phone", null)
        .containsEntry("invite_id", inviteId);
  }

  @Test
  void CLEARED로_비운_자리는_문자_그만_받음으로_읽히고_다시_초대하면_풀린다() {
    String phone = newPhone();
    seat(room, "TENANT", member(), "CONNECTED", null);
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);
    assertThat(counterpartOptedOut()).isFalse();

    assertThat(clear(room, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.CLEARED);
    assertThat(counterpartOptedOut()).isTrue();

    // 번호 고치기(03 B): 새 번호가 채워지면 과거 회차의 그만 받기는 보지 않는다(#83 7258751441)
    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> parties.findById(party).orElseThrow().reinvite(newPhone()));
    assertThat(counterpartOptedOut()).isFalse();
  }

  @Test
  void 거주_종료_호실의_초대됨_자리도_CLEARED다() {
    UUID ended = room("ENDED", null);
    String phone = newPhone();
    UUID party = seat(ended, "LANDLORD", null, "INVITED", phone);

    assertThat(clear(ended, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.CLEARED);
    assertThat(row(party)).containsEntry("invite_phone", null);
  }

  @Test
  void 거절된_자리는_번호를_비우고_CLEARED_QUIET이고_거절됨으로_남는다() {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", null, "REJECTED", phone);

    assertThat(clear(room, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.CLEARED_QUIET);

    assertThat(row(party)).containsEntry("status", "REJECTED").containsEntry("invite_phone", null);
  }

  @Test
  void 초대한_측이_탈퇴한_자리는_번호를_비우고_CLEARED_QUIET다() {
    String phone = newPhone();
    seat(room, "TENANT", null, "WITHDRAWN", null);
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);

    assertThat(clear(room, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.CLEARED_QUIET);

    assertThat(row(party)).containsEntry("status", "INVITED").containsEntry("invite_phone", null);
  }

  @Test
  void 번호가_다르면_UNCHANGED이고_번호를_남긴다() {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);

    assertThat(clear(room, party, hmac(newPhone()))).isEqualTo(InvitePhoneClearResult.UNCHANGED);

    assertThat(row(party)).containsEntry("invite_phone", phone);
  }

  @Test
  void 이미_비운_자리는_UNCHANGED다() {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);
    assertThat(clear(room, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.CLEARED);

    assertThat(clear(room, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.UNCHANGED);
    assertThat(row(party)).containsEntry("status", "INVITED").containsEntry("invite_phone", null);
  }

  @ParameterizedTest
  @ValueSource(strings = {"NUMBER_ONLY", "WITHDRAWN"})
  void 초대됨_거절됨이_아닌_자리는_번호가_같아도_UNCHANGED다(String status) {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", null, status, phone);

    assertThat(clear(room, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.UNCHANGED);

    assertThat(row(party)).containsEntry("status", status).containsEntry("invite_phone", phone);
  }

  @ParameterizedTest
  @ValueSource(strings = {"CONNECTED", "SHARING_STOPPED"})
  void 연결된_자리는_번호가_남아_있어도_UNCHANGED다(String status) {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", member(), status, phone);

    assertThat(clear(room, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.UNCHANGED);

    assertThat(row(party)).containsEntry("invite_phone", phone);
  }

  @Test
  void 정산_완료_호실은_UNCHANGED다() {
    UUID settled = room("SETTLED", null);
    String phone = newPhone();
    UUID party = seat(settled, "LANDLORD", null, "INVITED", phone);

    assertThat(clear(settled, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.UNCHANGED);
    assertThat(row(party)).containsEntry("invite_phone", phone);
  }

  @Test
  void 합류_전_기록은_UNCHANGED다() {
    UUID joined = room("LIVING", room);
    String phone = newPhone();
    UUID party = seat(joined, "LANDLORD", null, "INVITED", phone);

    assertThat(clear(joined, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.UNCHANGED);
    assertThat(row(party)).containsEntry("invite_phone", phone);
  }

  @Test
  void 다른_호실의_자리나_없는_자리는_UNCHANGED다() {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);
    UUID other = room("LIVING", null);

    assertThat(clear(other, party, hmac(phone))).isEqualTo(InvitePhoneClearResult.UNCHANGED);
    assertThat(clear(room, UUID.randomUUID(), hmac(phone)))
        .isEqualTo(InvitePhoneClearResult.UNCHANGED);
    assertThat(row(party)).containsEntry("invite_phone", phone);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "abc", "01012345678"})
  void 번호_HMAC_형식이_아니면_IllegalArgumentException이고_값은_문구에_없다(String bad) {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);

    assertThatThrownBy(() -> clear(room, party, bad))
        .isInstanceOf(IllegalArgumentException.class)
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain(phone));
    assertThat(row(party)).containsEntry("invite_phone", phone);
  }

  @Test
  void 대문자_HMAC은_형식이_아니라_IllegalArgumentException이다() {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);

    assertThatThrownBy(() -> clear(room, party, hmac(phone).toUpperCase()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(row(party)).containsEntry("invite_phone", phone);
  }

  @Test
  void 트랜잭션_밖에서_부르면_IllegalTransactionStateException이고_번호를_남긴다() {
    String phone = newPhone();
    UUID party = seat(room, "LANDLORD", null, "INVITED", phone);

    assertThatThrownBy(() -> optOuts.clearInvitePhoneForOptOut(room, party, hmac(phone)))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThat(row(party)).containsEntry("invite_phone", phone);
  }

  private InvitePhoneClearResult clear(UUID roomRecordId, UUID partyId, String phoneHmac) {
    return new TransactionTemplate(transactions)
        .execute(status -> optOuts.clearInvitePhoneForOptOut(roomRecordId, partyId, phoneHmac));
  }

  private boolean counterpartOptedOut() {
    return reader.read(room, PartySide.TENANT).counterpart().optedOut();
  }

  private String hmac(String phone) {
    return phoneHmacs.phoneHmac(phone);
  }

  private UUID room(String status, UUID joinedInto) {
    UUID id = UUID.randomUUID();
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, joined_into_id, joined_at, ended_at,
           settled_at, created_at, version)
        VALUES (?, ?, '302호', ?, 'TENANT', ?, ?, ?, ?, CURRENT_TIMESTAMP, 0)
        """,
        id,
        REGION,
        status,
        joinedInto,
        joinedInto == null ? null : now,
        status.equals("LIVING") ? null : now,
        status.equals("SETTLED") ? now : null);
    return id;
  }

  private UUID seat(UUID roomId, String side, UUID memberId, String status, String invitePhone) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.party
          (id, room_record_id, side, member_id, invite_phone, status, invite_id, connected_at,
           sharing_stopped_at, created_at, version)
        VALUES (?, ?, ?, ?, ?, ?, ?,
          CASE WHEN CAST(? AS varchar) IN ('CONNECTED', 'SHARING_STOPPED') THEN CURRENT_TIMESTAMP END,
          CASE WHEN CAST(? AS varchar) = 'SHARING_STOPPED' THEN CURRENT_TIMESTAMP END,
          CURRENT_TIMESTAMP, 0)
        """,
        id,
        roomId,
        side,
        memberId,
        invitePhone,
        status,
        UUID.randomUUID(),
        status,
        status);
    return id;
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private Map<String, Object> row(UUID party) {
    return jdbc.queryForMap(
        "SELECT status, invite_phone, invite_id FROM state.party WHERE id = ?", party);
  }

  private UUID inviteId(UUID party) {
    return jdbc.queryForObject("SELECT invite_id FROM state.party WHERE id = ?", UUID.class, party);
  }

  /** 다른 테스트와 겹치지 않는 휴대폰 번호(숫자만). */
  private static String newPhone() {
    return "010" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
  }
}
