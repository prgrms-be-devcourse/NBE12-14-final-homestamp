package com.chilsuitjo.back.photo.service;

import static com.chilsuitjo.back.photo.service.PhotoThirdPartyCommand.ERASE;
import static com.chilsuitjo.back.photo.service.PhotoThirdPartyCommand.OPERATOR;
import static com.chilsuitjo.back.photo.service.PhotoThirdPartyCommand.REQUEST;
import static com.chilsuitjo.back.photo.service.PhotoThirdPartyCommand.REQUESTED_ON;
import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.BackApplication;
import com.chilsuitjo.back.global.common.PartySide;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 사진 속 다른 사람의 요청 운영 명령(#691). 인자 오류는 앱 문맥을 띄우기 전에 종료 2이고, 실제 실행은 시험 DB에 붙은 따로 된 앱 문맥(웹·예약 작업 없음)이
 * 같은 서비스 코드로 지우는지 본다. 명령 문맥은 실제 시계를 쓴다.
 */
class PhotoThirdPartyCommandTest extends PhotoAttachTestSupport {

  private static final String PHOTO = "0198c0de-0000-7000-8000-000000000001";

  @Autowired private DataSource dataSource;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  @ParameterizedTest
  @ValueSource(
      strings = {
        REQUEST + "=" + PHOTO + " " + OPERATOR + "=sejin",
        ERASE + "=" + PHOTO + " " + OPERATOR + "=sejin",
        ERASE + "=" + PHOTO + " " + REQUESTED_ON + "=2026-11-20",
        ERASE + "=" + PHOTO + " " + OPERATOR + "=sejin " + REQUESTED_ON + "=11/20",
        ERASE + "=" + PHOTO + " " + OPERATOR + "=ops:sejin " + REQUESTED_ON + "=2026-11-20",
        ERASE + "=not-a-uuid " + OPERATOR + "=sejin " + REQUESTED_ON + "=2026-11-20",
        REQUEST + "=" + PHOTO + " " + ERASE + "=" + PHOTO,
        REQUEST + "=" + PHOTO + " --spring.datasource.url=jdbc:postgresql://elsewhere/db",
        REQUEST + "=" + PHOTO + " " + REQUEST + "=" + PHOTO,
        "--photo-third-party-erse=" + PHOTO,
        REQUEST
      })
  void 틀린_인자는_앱을_띄우기_전에_종료_2(String args) {
    assertThat(run(args.split(" "), new String[0])).isEqualTo(2);
    assertThat(err()).contains("사용:");
  }

  @Test
  void 이_명령의_인자가_하나라도_있으면_앱_기동으로_넘어가지_않는다() {
    assertThat(PhotoThirdPartyCommand.isRequested(new String[] {"--photo-third-party-x"})).isTrue();
    assertThat(PhotoThirdPartyCommand.isRequested(new String[] {"--server.port=8080"})).isFalse();
  }

  @Test
  void 기한이_지났으면_명령이_파일만_지우고_다시_돌리면_종료_0_다른_담당은_종료_3() {
    UUID photo = existingPhoto(caseTarget(), PartySide.TENANT, NOW.minusSeconds(60), false);
    String requestedOn = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(11).toString();

    assertThat(run(erase(photo, "sejin", requestedOn), db())).isZero();
    assertThat(out()).contains("지움: " + photo);
    assertThat(
            jdbc.queryForObject(
                "SELECT erase_reason FROM state.photo_visibility WHERE photo_id = ?",
                String.class,
                photo))
        .isEqualTo("THIRD_PARTY");
    assertThat(
            jdbc.queryForObject(
                "SELECT actor_key FROM record.action WHERE photo_id = ?", String.class, photo))
        .isEqualTo("ops:sejin");

    assertThat(run(erase(photo, "sejin", requestedOn), db())).isZero();
    assertThat(out()).contains("이미 이 담당이 지웠어요");
    assertThat(run(erase(photo, "hyeseung", requestedOn), db())).isEqualTo(3);
    assertThat(out()).contains("이미 지운 사진");
  }

  @Test
  void 기한_전이면_종료_3이고_요청_알림은_종료_0_없는_사진은_종료_4() {
    UUID photo = existingPhoto(caseTarget(), PartySide.TENANT, NOW.minusSeconds(60), false);
    String today = LocalDate.now(ZoneId.of("Asia/Seoul")).toString();

    assertThat(run(erase(photo, "sejin", today), db())).isEqualTo(3);
    assertThat(out()).contains("기한 전");
    assertThat(run(new String[] {REQUEST + "=" + photo}, db())).isZero();
    assertThat(out()).contains("올린 측에 요청 알림을 남겼어요");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.in_app_notification"
                    + " WHERE topic = 'PHOTO_ERASE_REQUESTED' AND target_id = ?",
                Long.class,
                photo))
        .isEqualTo(1);
    assertThat(run(new String[] {REQUEST + "=" + UUID.randomUUID()}, db())).isEqualTo(4);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void 사진을_올린_측이_탈퇴했으면_요청_알림_없이_종료_5(boolean seatWithdrawn) {
    UUID photo = existingPhoto(caseTarget(), PartySide.TENANT, NOW.minusSeconds(60), false);
    if (seatWithdrawn) {
      jdbc.update(
          "UPDATE state.party SET status = 'WITHDRAWN', member_id = NULL WHERE id = ?",
          tenantParty);
    } else {
      jdbc.update(
          "UPDATE state.member SET status = 'WITHDRAWN', withdrawn_at = CURRENT_TIMESTAMP WHERE id = ?",
          tenant);
    }

    assertThat(run(new String[] {REQUEST + "=" + photo}, db())).isEqualTo(5);
    assertThat(out()).contains("올린 측이 활동 중인 회원이 아니라 알리지 못했어요");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM state.in_app_notification"
                    + " WHERE topic = 'PHOTO_ERASE_REQUESTED' AND target_id = ?",
                Long.class,
                photo))
        .isZero();
  }

  // ---- 도움 ----

  private static String[] erase(UUID photo, String operator, String requestedOn) {
    return new String[] {
      ERASE + "=" + photo, OPERATOR + "=" + operator, REQUESTED_ON + "=" + requestedOn
    };
  }

  private String[] db() {
    HikariDataSource db;
    try {
      db = dataSource.unwrap(HikariDataSource.class);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
    return new String[] {
      "--spring.profiles.active=test",
      "--spring.datasource.url=" + db.getJdbcUrl(),
      "--spring.datasource.username=" + db.getUsername(),
      "--spring.datasource.password=" + db.getPassword()
    };
  }

  private int run(String[] args, String[] extraArgs) {
    out.reset();
    err.reset();
    return PhotoThirdPartyCommand.compute(
        args,
        extraArgs,
        BackApplication.class,
        new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
  }

  private String out() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private String err() {
    return err.toString(StandardCharsets.UTF_8);
  }
}
