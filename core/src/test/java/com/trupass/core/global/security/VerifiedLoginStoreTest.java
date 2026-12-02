package com.trupass.core.global.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.support.PasskeyTestProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class VerifiedLoginStoreTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final VerifiedLoginStore store;

  VerifiedLoginStoreTest() {
    given(redis.opsForValue()).willReturn(values);
    store = new VerifiedLoginStore(redis, PasskeyTestProperties.properties());
  }

  @Test
  void ID_토큰은_처음_제출될_때만_차지한다() {
    // 사용 기록은 ID 토큰 허용 나이(5분)의 두 배 동안 둔다. 그보다 오래된 토큰은 나이 검사에서 먼저 걸린다.
    given(values.setIfAbsent("auth:google-token-used:abc", "1", Duration.ofMinutes(10)))
        .willReturn(true, false);

    assertThat(store.claimToken("abc")).isTrue();
    assertThat(store.claimToken("abc")).isFalse();
  }

  @Test
  void Redis가_답하지_않으면_ID_토큰을_차지하지_못한_것으로_본다() {
    given(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).willReturn(null);
    assertThat(store.claimToken("abc")).isFalse();

    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(values)
        .setIfAbsent(anyString(), anyString(), any(Duration.class));
    assertThat(store.claimToken("abc")).isFalse();
  }

  @Test
  void 검증된_세션의_식별자를_최근_로그인_창만큼_둔다() {
    store.markVerified(7L, "session-a");

    verify(values).set("auth:recent-login:7", "session-a", Duration.ofMinutes(10));
  }

  @Test
  void 표식을_쓰지_못해도_로그인을_막지_않는다() {
    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(values)
        .set(anyString(), anyString(), any(Duration.class));

    assertThatCode(() -> store.markVerified(7L, "session-a")).doesNotThrowAnyException();
  }

  @Test
  void 저장된_세션_식별자를_읽는다() {
    given(values.get("auth:recent-login:7")).willReturn("session-a");
    given(values.get("auth:recent-login:8")).willReturn(" ");

    assertThat(store.verifiedSessionId(7L)).contains("session-a");
    assertThat(store.verifiedSessionId(8L)).as("빈 값").isEmpty();
    assertThat(store.verifiedSessionId(9L)).isEmpty();
  }

  @Test
  void 표식을_읽지_못하면_삼키지_않고_던진다() {
    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(values)
        .get(anyString());

    assertThatThrownBy(() -> store.verifiedSessionId(7L)).isInstanceOf(DataAccessException.class);
  }
}
