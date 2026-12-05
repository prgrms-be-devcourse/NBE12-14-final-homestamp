package com.chilsuitjo.back.notification.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chilsuitjo.back.notification.rule.RequestKind;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlProcessor.DocumentMatcher;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/**
 * 미확인을 켤 종류(#370 K-11 1차 + 점검 확인 #460 + 거주 종료 요청 A-10): 도메인 후속이 아직 없는 종류는 켜지 못한다. 점검 확인은 리스너가 붙어 켤
 * 수 있지만 기본값에는 없고, 거주 종료 요청은 v0.3부터 기본값에 있다(A-10 (4)).
 */
class UnconfirmedKindsGuardTest {

  private static UnconfirmedStateStore store(List<RequestKind> kinds) {
    return new UnconfirmedStateStore(null, null, null, null, null, null, null, kinds);
  }

  @Test
  void 하자_확인_종료_확인_점검_확인_거주_종료_요청을_켤_수_있다() {
    assertThat(store(List.of(RequestKind.DEFECT_CONFIRM, RequestKind.CLOSE_CONFIRM)).enabledKinds())
        .containsExactlyInAnyOrder(RequestKind.DEFECT_CONFIRM, RequestKind.CLOSE_CONFIRM);
    assertThat(store(List.of(RequestKind.INSPECTION_CONFIRM)).enabledKinds())
        .containsExactly(RequestKind.INSPECTION_CONFIRM);
    assertThat(store(List.of(RequestKind.END_REQUEST)).enabledKinds())
        .containsExactly(RequestKind.END_REQUEST);
    assertThat(store(List.of()).enabledKinds()).isEmpty();
  }

  @Test
  void 기본_종류는_하자_확인_종료_확인_거주_종료_요청이고_점검_확인은_없다() {
    YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new ClassPathResource("application.yml"));
    // 프로필 구역(prod는 v0.3부터 작업자를 켬)을 빼고 기본 구역만 본다
    yaml.setDocumentMatchers(properties ->
        properties.containsKey("spring.config.activate.on-profile")
            ? DocumentMatcher.MatchStatus.NOT_FOUND
            : DocumentMatcher.MatchStatus.FOUND);
    String kinds = yaml.getObject().getProperty("app.wait.unconfirmed-worker.kinds");
    assertThat(List.of(kinds.split(",")))
        .containsExactlyInAnyOrder("DEFECT_CONFIRM", "CLOSE_CONFIRM", "END_REQUEST");
    // 작업자를 켜는 것은 따로다(기본 꺼짐)
    assertThat(yaml.getObject().getProperty("app.wait.unconfirmed-worker.enabled"))
        .isEqualTo("false");
  }

  @Test
  @Tag("invariant-02")
  void 돈의_합의를_묻는_요청은_미확인을_켤_수_있는_종류에_없다() {
    // 합의(돈·정산 항목)는 미확인으로는 절대 생기지 않는다(03 5장 불변식 2)
    List<RequestKind> money =
        List.of(RequestKind.PROPOSAL, RequestKind.AMOUNT_CONFIRM, RequestKind.SETTLE_FINISH);
    assertThat(UnconfirmedStateStore.FIRST_KINDS).doesNotContainAnyElementsOf(money);
    for (RequestKind kind : money) {
      assertThatThrownBy(() -> store(List.of(kind))).isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void 그_밖의_종류를_켜면_기동하지_않는다() {
    EnumSet<RequestKind> others =
        EnumSet.complementOf(EnumSet.copyOf(UnconfirmedStateStore.FIRST_KINDS));
    assertThat(others).isNotEmpty();
    for (RequestKind kind : others) {
      assertThatThrownBy(() -> store(List.of(kind))).isInstanceOf(IllegalStateException.class);
    }
  }
}
