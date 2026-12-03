package com.chilsuitjo.back.global.config.ssm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 가짜 업체 시험 키: 표시({@code fake-target=true})와 함께일 때만 받고, 없으면 이전과 같다. */
class SsmAppParameterMapperFakeTargetTest {

  private static final String PREFIX = "/homestamp/prod/app/";
  private static final String FAKE_URL = "http://172.17.0.1:18998";

  private static List<SsmConfigParameter> base() {
    return new ArrayList<>(SsmTestParameterSource.validParameters());
  }

  private static SsmConfigParameter string(String key, String value) {
    return new SsmConfigParameter(PREFIX + key, value, "String");
  }

  private static List<SsmConfigParameter> fake() {
    List<SsmConfigParameter> parameters = base();
    parameters.add(string("app.sms.solapi.fake-target", "true"));
    parameters.add(string("app.sms.solapi.base-url", FAKE_URL));
    return parameters;
  }

  @Test
  void 시험_키가_없으면_이전과_같은_속성만_나온다() {
    Map<String, Object> properties = SsmAppParameterMapper.toProperties(base());
    assertFalse(properties.containsKey("app.sms.solapi.fake-target"));
    assertFalse(properties.containsKey("app.sms.solapi.base-url"));
    assertFalse(properties.keySet().stream().anyMatch(key -> key.startsWith("sms.daily.")));
    assertFalse(properties.containsKey("app.sms.solapi.recipients"));
  }

  @Test
  void 표시와_주소와_한도를_함께_받는다() {
    List<SsmConfigParameter> parameters = fake();
    parameters.add(string("sms.daily.total", "100000"));
    parameters.add(string("sms.daily.recipient", "1000"));
    parameters.add(string("sms.daily.member", "100000"));
    parameters.add(string("sms.daily.verify-reserve", "1000"));

    SsmAppParameterMapper.Mapped mapped = SsmAppParameterMapper.map(parameters);

    assertEquals("true", mapped.properties().get("app.sms.solapi.fake-target"));
    assertEquals(FAKE_URL, mapped.properties().get("app.sms.solapi.base-url"));
    assertEquals("100000", mapped.properties().get("sms.daily.total"));
    assertEquals("1000", mapped.properties().get("sms.daily.verify-reserve"));
    assertEquals(List.of(), mapped.ignoredKeys());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "app.sms.solapi.base-url",
        "app.sms.solapi.recipients",
        "sms.daily.total",
        "sms.daily.recipient",
        "sms.daily.member",
        "sms.daily.verify-reserve"
      })
  void 표시_없이_시험_키만_있으면_시작하지_않는다(String key) {
    List<SsmConfigParameter> parameters = base();
    String value =
        switch (key) {
          case "app.sms.solapi.base-url" -> FAKE_URL;
          case "app.sms.solapi.recipients" -> "all";
          default -> "100";
        };
    parameters.add(string(key, value));
    IllegalStateException error =
        assertThrows(IllegalStateException.class, () -> SsmAppParameterMapper.map(parameters));
    assertTrue(error.getMessage().contains(key), error.getMessage());
  }

  @Test
  void 표시만_있고_주소가_없으면_시작하지_않는다() {
    List<SsmConfigParameter> parameters = base();
    parameters.add(string("app.sms.solapi.fake-target", "true"));
    IllegalStateException error =
        assertThrows(IllegalStateException.class, () -> SsmAppParameterMapper.map(parameters));
    assertTrue(error.getMessage().contains("app.sms.solapi.base-url"), error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"false", "TRUE", "yes", "1"})
  void 표시는_true만_받고_값은_문구에_넣지_않는다(String value) {
    List<SsmConfigParameter> parameters = base();
    parameters.add(string("app.sms.solapi.fake-target", value));
    parameters.add(string("app.sms.solapi.base-url", FAKE_URL));
    IllegalStateException error =
        assertThrows(IllegalStateException.class, () -> SsmAppParameterMapper.map(parameters));
    assertTrue(error.getMessage().contains("app.sms.solapi.fake-target"), error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "abc", "01", "10000000", "1.5"})
  void 한도는_1_이상_정수만_받는다(String value) {
    List<SsmConfigParameter> parameters = fake();
    parameters.add(string("sms.daily.total", value));
    IllegalStateException error =
        assertThrows(IllegalStateException.class, () -> SsmAppParameterMapper.map(parameters));
    assertTrue(error.getMessage().contains("sms.daily.total"), error.getMessage());
  }

  @Test
  void 시험_키를_SecureString으로_넣으면_형식이_틀렸다고_거절한다() {
    List<SsmConfigParameter> parameters = base();
    parameters.add(
        new SsmConfigParameter(PREFIX + "app.sms.solapi.fake-target", "true", "SecureString"));
    parameters.add(string("app.sms.solapi.base-url", FAKE_URL));
    assertThrows(IllegalStateException.class, () -> SsmAppParameterMapper.map(parameters));
  }

  @Test
  void 표시와_함께면_받는_범위_all을_받고_허용_목록은_그대로_둔다() {
    List<SsmConfigParameter> parameters = fake();
    parameters.add(string("app.sms.solapi.recipients", "all"));

    SsmAppParameterMapper.Mapped mapped = SsmAppParameterMapper.map(parameters);

    assertEquals("all", mapped.properties().get("app.sms.solapi.recipients"));
    assertEquals(List.of(), mapped.ignoredKeys());
  }

  @ParameterizedTest
  @ValueSource(strings = {"team-only", "ALL", "all ", "everyone"})
  void 시험_받는_범위는_all만_받는다(String value) {
    List<SsmConfigParameter> parameters = fake();
    parameters.add(string("app.sms.solapi.recipients", value));
    IllegalStateException error =
        assertThrows(IllegalStateException.class, () -> SsmAppParameterMapper.map(parameters));
    assertTrue(error.getMessage().contains("app.sms.solapi.recipients"), error.getMessage());
  }
}
