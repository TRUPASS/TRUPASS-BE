package com.trupass.core.global.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.global.config.TrupassProperties;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

class InternalApiAccessTest {
  private static final String KEY = "0123456789abcdef-internal";

  @Test
  void 키가_같으면_연다() {
    assertThat(granted(access(KEY, null), KEY)).isTrue();
    // .env에 줄바꿈이나 빈칸이 딸려 와도 같은 키다
    assertThat(granted(access(KEY + " ", null), KEY)).isTrue();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " ", "0123456789abcdef", "0123456789abcdef-internal2", "틀린 키"})
  void 키가_없거나_다르면_막는다(String given) {
    assertThat(granted(access(KEY, null), given)).isFalse();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " ", "아무 값"})
  void 서버에_키가_없으면_무엇을_보내도_막는다(String given) {
    assertThat(granted(access("", null), given)).isFalse();
    assertThat(granted(access("  ", null), given)).isFalse();
  }

  @Test
  void 키를_요구하지_않는_설정에서는_없어도_연다() {
    assertThat(granted(access("", false), null)).isTrue();
    assertThat(granted(access(KEY, true), null)).isFalse();
  }

  private static boolean granted(InternalApiAccess access, String given) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/tools/x");
    if (given != null) {
      request.addHeader(InternalApiAccess.KEY_HEADER, given);
    }
    return access.authorize(() -> null, new RequestAuthorizationContext(request)).isGranted();
  }

  /** {@code required}가 null이면 설정하지 않은 서버(운영)다. */
  private static InternalApiAccess access(String key, Boolean required) {
    Map<String, String> values = new HashMap<>();
    values.put("trupass.services.agent-internal-api-key", key);
    if (required != null) {
      values.put("trupass.services.internal-api-key-required", required.toString());
    }
    return new InternalApiAccess(
        new Binder(new MapConfigurationPropertySource(values))
            .bindOrCreate("trupass", TrupassProperties.class));
  }
}
