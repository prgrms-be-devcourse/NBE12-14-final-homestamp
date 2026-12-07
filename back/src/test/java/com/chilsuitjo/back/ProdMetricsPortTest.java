package com.chilsuitjo.back;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.global.config.ssm.SsmTestParameterSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 운영 지표 수집 경로(04 11장 "수집 경로"). prod는 Actuator를 앱 포트와 떨어진 관리 포트로 열고, 그 포트에서 health·prometheus만 준다.
 * 모니터링 EC2가 로그인 없이 지표를 가져가고, 배포 스크립트의 헬스 체크는 앱 포트의 {@code /healthz}로 된다(deploy.sh가 이전 이미지의 {@code
 * /actuator/health}와 함께 봄). 앱 포트에서는 지표를 주지 않는다(nginx도 /actuator를 막지만 앱이 한 번 더 막는다). 실제 포트 두 개를 띄워
 * 보안 필터가 두 서버에서 어떻게 도는지 본다.
 */
@Import(ProdTestSchema.MigratedDatabase.class)
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "management.server.port=0",
      "app.sms.mode=disabled",
      "app.delivery.poller.enabled=false",
      "app.outbox.worker.enabled=false",
      // yml prod는 재통지 작업자를 켠다(v0.4). 문자를 끈 판은 재통지 작업자도 꺼야 시작한다(RenotifySchedulerTest가 거절을 봄)
      "app.wait.renotify-worker.enabled=false",
      "app.photo-erase.worker.enabled=true",
      "app.photo-erase.worker.interval-ms=86400000"
    })
// 테스트는 기본으로 지표 내보내기(Prometheus 레지스트리)를 끈다. 운영 jar에는 이 끄기가 없어 여기서만 다시 켠다
@AutoConfigureMetrics
@ActiveProfiles("prod")
class ProdMetricsPortTest {

  @BeforeAll
  static void provideFakeSsmSettings() {
    SsmTestParameterSource.setParameters(SsmTestParameterSource.validParameters());
  }

  @AfterAll
  static void resetFakeSsmSettings() {
    SsmTestParameterSource.reset();
  }

  @Autowired private HealthEndpointGroups healthGroups;
  @LocalServerPort private int appPort;
  @LocalManagementPort private int managementPort;

  private final HttpClient http = HttpClient.newHttpClient();

  private HttpResponse<String> get(int port, String path) throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void 관리_포트는_앱_포트와_다르다() {
    assertThat(managementPort).isPositive().isNotEqualTo(appPort);
  }

  @Test
  void 관리_포트의_prometheus는_로그인_없이_지표를_준다() throws Exception {
    get(appPort, "/api/me"); // 요청 지표가 하나는 생기게
    HttpResponse<String> res = get(managementPort, "/actuator/prometheus");
    assertThat(res.statusCode()).isEqualTo(200);
    assertThat(res.body())
        .contains("jvm_memory_used_bytes")
        .contains("hikaricp_connections_max")
        .contains("application=\"homestamp\"");
  }

  @Test
  void 지표에는_주소_틀만_있고_번호나_ID가_없다() throws Exception {
    get(appPort, "/api/rooms/01a23800-0000-7000-8000-000000000000"); // 401이어도 지표는 남는다
    String body = get(managementPort, "/actuator/prometheus").body();
    assertThat(body)
        .doesNotContain("01a23800-0000-7000-8000-000000000000")
        .doesNotContain("Bearer ");
    // 번호 모양은 지표 이름·라벨·설명에서 본다. 값은 시간 소수(0.0106123456 등)가 우연히 같은 모양이 되어 흔들렸다(CI 2026-12-07, #981)
    assertThat(withoutSampleValues(body)).doesNotContainPattern(PHONE);
  }

  @Test
  void 번호_검사는_지표_값의_숫자가_아니라_이름과_라벨을_본다() {
    String sample =
        "# HELP x_seconds 걸린 시간\n"
            + "x_seconds_sum{uri=\"/api/rooms/{id}\"} 0.0106123456\n"
            + "leak{phone=\"01012345678\"} 1.0 1765000000000\n";
    // 전에는 값의 숫자가 걸렸다
    assertThat("x_seconds_sum 0.0106123456").containsPattern(PHONE);
    assertThat(withoutSampleValues(sample))
        .doesNotContain("0.0106123456")
        .doesNotContain("1765000000000")
        .contains("# HELP x_seconds 걸린 시간")
        .containsPattern(PHONE); // 라벨에 든 번호는 그대로 잡는다
  }

  private static final String PHONE = "01[016789][0-9]{7,8}\\b(?![.0-9])";

  /** 지표 줄에서 값(과 있으면 시각)만 뺀다. 이름·라벨과 설명 줄(#)은 그대로 둔다. */
  private static String withoutSampleValues(String body) {
    return body.lines()
        .map(line -> line.startsWith("#") ? line : line.replaceFirst(" [^ ]+( -?[0-9]+)?$", ""))
        .collect(java.util.stream.Collectors.joining("\n"));
  }

  @Test
  void 관리_포트는_health와_prometheus_말고는_열지_않는다() throws Exception {
    assertThat(get(managementPort, "/actuator/health").statusCode()).isEqualTo(200);
    for (String path :
        new String[] {
          "/actuator/env", "/actuator/beans", "/actuator/configprops", "/actuator/heapdump"
        }) {
      assertThat(get(managementPort, path).statusCode()).as(path).isIn(401, 404);
    }
  }

  @Test
  void 앱_포트는_지표를_주지_않는다() throws Exception {
    HttpResponse<String> res = get(appPort, "/actuator/prometheus");
    assertThat(res.statusCode()).isIn(401, 404);
    assertThat(res.body()).doesNotContain("jvm_memory_used_bytes");
  }

  @Test
  void 배포_헬스_체크는_앱_포트의_healthz에서_UP이다() throws Exception {
    HttpResponse<String> res = get(appPort, "/healthz");
    assertThat(res.statusCode()).isEqualTo(200);
    assertThat(res.body()).contains("\"status\":\"UP\"");
  }

  @Test
  void 앱_포트의_예전_헬스_주소는_없어서_배포가_그것으로_UP을_오인하지_않는다() throws Exception {
    // deploy.sh는 /healthz와 /actuator/health를 모두 본다. 새 이미지에서 /healthz가 DOWN이면 다른 주소가 UP으로 대신 답하면 안
    // 된다
    assertThat(get(appPort, "/actuator/health").statusCode()).isEqualTo(404);
  }

  @Test
  void 배포_헬스_체크는_DB를_포함한_전체_상태다() {
    // DB에 닿지 못하면 DOWN(503)이라 헬스 체크를 통과하지 못하고 전환하지 않는다(런북 배포-블루그린 "헬스 체크")
    HealthEndpointGroup deploy = healthGroups.get("deploy");
    assertThat(deploy).isNotNull();
    assertThat(deploy.isMember("db")).isTrue();
    assertThat(deploy.isMember("diskSpace")).isTrue();
  }

  @Test
  void 헬스_응답에는_상태만_있고_구성_요소나_세부가_없다() throws Exception {
    assertThat(get(appPort, "/healthz").body()).isEqualTo("{\"status\":\"UP\"}");
    // 관리 포트의 전체 health는 그룹 이름(deploy·liveness·readiness)만 더한다. DB 주소·디스크 경로 같은 세부는 주지 않는다
    assertThat(get(managementPort, "/actuator/health").body())
        .contains("\"status\":\"UP\"")
        .doesNotContain("components")
        .doesNotContain("details")
        .doesNotContain("jdbc")
        .doesNotContain("database");
  }

  @Test
  void 사용자_API는_그대로_로그인이_필요하다() throws Exception {
    assertThat(get(appPort, "/api/me").statusCode()).isEqualTo(401);
    assertThat(get(managementPort, "/api/me").statusCode()).isIn(401, 404);
  }
}
