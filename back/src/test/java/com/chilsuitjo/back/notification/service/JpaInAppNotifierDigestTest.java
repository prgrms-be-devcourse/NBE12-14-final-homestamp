package com.chilsuitjo.back.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import com.chilsuitjo.back.global.common.TargetKind;
import com.chilsuitjo.back.notification.dto.InfoCommand;
import com.chilsuitjo.back.notification.dto.RequestTarget;
import com.chilsuitjo.back.notification.repository.InAppNotificationRepository;
import com.chilsuitjo.back.notification.rule.InAppTopic;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/** 하루 묶음 알림(06 NOTI-7b, PHO-5d "상대의 오늘 묶음 알림 개수가 1 늘어난다"). 실제 PostgreSQL에서 upsert를 본다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class JpaInAppNotifierDigestTest {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  /** 서울 2026-11-30 10:00. */
  private static final Instant MORNING = Instant.parse("2026-11-30T01:00:00.123456Z");

  @Autowired private InAppNotificationRepository notifications;
  @Autowired private ActiveRecipients recipients;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transaction;

  private UUID me;
  private UUID room;

  @BeforeEach
  void setUp() {
    me = member();
    room = room();
  }

  @Test
  void NOTI_7b_같은_날_같은_호실이면_한_줄에_개수만_는다() {
    erased(MORNING);
    erased(MORNING.plusSeconds(3600));

    List<Map<String, Object>> rows = rows();
    assertThat(rows).hasSize(1);
    Map<String, Object> row = rows.getFirst();
    assertThat(row.get("group_count")).isEqualTo(2);
    assertThat(row.get("group_key")).isEqualTo("PHOTO_ERASED:" + room + ":2026-11-30");
    assertThat(row.get("kind")).isEqualTo("INFO");
    assertThat(row.get("topic")).isEqualTo("PHOTO_ERASED");
    assertThat(row.get("target_kind")).isNull();
    // 만든 시각·만료는 첫 줄 그대로
    assertThat(((Timestamp) row.get("created_at")).toInstant()).isEqualTo(MORNING);
    assertThat(((Timestamp) row.get("expires_at")).toInstant())
        .isEqualTo(MORNING.plus(Duration.ofDays(30)));
  }

  @Test
  void 읽은_뒤_같은_날_또_지우면_다시_안_읽음이다() {
    erased(MORNING);
    jdbc.update(
        "UPDATE state.in_app_notification SET read_at = CURRENT_TIMESTAMP WHERE member_id = ?", me);

    erased(MORNING.plusSeconds(60));

    assertThat(rows().getFirst().get("read_at")).isNull();
  }

  @Test
  void 서울_자정을_넘기면_새_줄이다() {
    Instant lateNight = Instant.parse("2026-11-30T14:59:59Z");
    erased(lateNight);
    erased(lateNight.plusSeconds(2));

    assertThat(rows())
        .extracting(row -> row.get("group_key"), row -> row.get("group_count"))
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("PHOTO_ERASED:" + room + ":2026-11-30", 1),
            org.assertj.core.groups.Tuple.tuple("PHOTO_ERASED:" + room + ":2026-12-01", 1));
  }

  @Test
  void 다른_호실이면_새_줄이다() {
    UUID otherRoom = room();
    erased(MORNING);
    notify(MORNING, new InfoCommand(me, otherRoom, InAppTopic.PHOTO_ERASED, null));

    assertThat(rows())
        .hasSize(2)
        .allSatisfy(row -> assertThat(row.get("group_count")).isEqualTo(1));
  }

  @Test
  void 탈퇴한_회원에게는_만들지_않는다() {
    jdbc.update(
        "UPDATE state.member SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE id = ?",
        me);

    erased(MORNING);

    assertThat(rows()).isEmpty();
  }

  @Test
  void 묶지_않는_주제는_지금처럼_한_줄씩이다() {
    UUID photo = UUID.randomUUID();
    var marked =
        new InfoCommand(
            me, room, InAppTopic.PHOTO_MARKED_WRONG, RequestTarget.of(TargetKind.PHOTO, photo));
    notify(MORNING, marked);
    notify(MORNING.plusSeconds(1), marked);

    assertThat(rows())
        .hasSize(2)
        .allSatisfy(row -> {
          assertThat(row.get("group_key")).isNull();
          assertThat(row.get("group_count")).isNull();
        });
  }

  private void erased(Instant at) {
    notify(at, new InfoCommand(me, room, InAppTopic.PHOTO_ERASED, null));
  }

  private void notify(Instant at, InfoCommand command) {
    var notifier =
        new JpaInAppNotifier(
            notifications, recipients, Clock.fixed(at, ZoneOffset.UTC), Duration.ofDays(30), SEOUL);
    transaction.executeWithoutResult(status -> notifier.notify(command));
  }

  private List<Map<String, Object>> rows() {
    return jdbc.queryForList(
        "SELECT kind, topic, group_key, group_count, target_kind, read_at, created_at, expires_at"
            + " FROM state.in_app_notification WHERE member_id = ? ORDER BY group_key, created_at",
        me);
  }

  private UUID member() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO state.member (id, status, created_at, version)"
            + " VALUES (?, 'ACTIVE', CURRENT_TIMESTAMP, 0)",
        id);
    return id;
  }

  private UUID room() {
    jdbc.update(
        "INSERT INTO state.region (code, sido, dong) VALUES ('9999999999', '테스트', '테스트동')"
            + " ON CONFLICT DO NOTHING");
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO state.room_record
          (id, region_code, alias, status, created_by_side, created_at, version)
        VALUES (?, '9999999999', '테스트 호실', 'LIVING', 'TENANT', CURRENT_TIMESTAMP, 0)
        """,
        id);
    return id;
  }
}
