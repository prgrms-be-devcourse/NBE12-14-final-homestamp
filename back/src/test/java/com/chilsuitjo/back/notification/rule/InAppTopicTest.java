package com.chilsuitjo.back.notification.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class InAppTopicTest {

  @Test
  void 하루_묶음_주제는_모두_호실_알림이다() {
    assertThat(Arrays.stream(InAppTopic.values()).filter(InAppTopic::dailyDigest))
        .isNotEmpty()
        .allSatisfy(topic -> assertThat(topic.roomScoped()).isTrue());
  }

  @Test
  void NOTI_7b_사진_지우기와_상대_다시_공유만_하루치를_묶는다() {
    assertThat(Arrays.stream(InAppTopic.values()).filter(InAppTopic::dailyDigest))
        .containsExactly(InAppTopic.PHOTO_ERASED, InAppTopic.COUNTERPART_SHARING_RESUMED);
  }
}
