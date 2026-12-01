package com.chilsuitjo.back.inspection.controller;

import static com.chilsuitjo.back.global.security.SecurityTestSupport.loginAs;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chilsuitjo.back.TestcontainersConfiguration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 활성화 설정 {@code app.room.end.actions-enabled}이 꺼진 기본값에서는 퇴거 점검 상세에 {@code finish}가 없다. 거주 종료 요청
 * 문자·안내가 연결되기 전이라 호실 상세의 {@code move-out}과 같이 숨긴다(#445). API 자체는 그대로 된다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "test.notification.wait-service=jpa")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InspectionFinishDisabledApiTest {

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;

  @Test
  void 설정이_꺼져_있으면_상세에_finish가_없지만_API는_된다() throws Exception {
    InspectionFinishApiTest.region(jdbc);
    UUID tenant = InspectionFinishApiTest.member(jdbc);
    UUID room = InspectionFinishApiTest.room(jdbc);
    InspectionFinishApiTest.seat(jdbc, room, "TENANT", tenant, "CONNECTED");
    UUID inspection = InspectionFinishApiTest.startMoveOut(mvc, room, tenant);

    mvc.perform(get("/api/inspections/{id}", inspection).with(loginAs(tenant)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.availableActions", not(hasItem("finish"))));
    mvc.perform(
            post("/api/inspections/{id}/finish", inspection)
                .with(loginAs(tenant))
                .header("Idempotency-Key", InspectionFinishApiTest.key()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ENDED"));
  }
}
