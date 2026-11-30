package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.chilsuitjo.back.TestcontainersConfiguration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * {@link InAppTopic}의 모든 값이 DB {@code ck_in_app_topic}에 들어 있는지 본다. 주제를 더하는 V 파일이 여럿 열려 있으면 늦게 병합되는
 * 쪽이 CHECK를 다시 만들며 다른 쪽 값을 빠뜨릴 수 있는데(V20 머리말), 그러면 그 주제의 알림 저장이 원인 업무까지 되돌린다. CHECK 정의를 읽어 비교한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
class InAppTopicCheckTest {

  @Autowired private JdbcTemplate jdbc;

  @Test
  void 모든_주제가_DB_CHECK에_있다() {
    String check =
        jdbc.queryForObject(
            "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'ck_in_app_topic'",
            String.class);
    List<String> topics = Arrays.stream(InAppTopic.values()).map(Enum::name).toList();

    assertThat(topics).allSatisfy(topic -> assertThat(check).contains("'" + topic + "'"));
  }
}
