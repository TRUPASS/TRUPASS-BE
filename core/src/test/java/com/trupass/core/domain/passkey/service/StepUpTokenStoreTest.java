package com.trupass.core.domain.passkey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.service.StepUpTokenStore.Grant;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.PasskeyTestProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class StepUpTokenStoreTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final StepUpTokenStore store;

  StepUpTokenStoreTest() {
    given(redis.opsForValue()).willReturn(values);
    store = new StepUpTokenStore(redis, PasskeyTestProperties.properties());
  }

  @Test
  void 토큰은_43자_난수이고_Redis에는_해시로_설정한_수명만큼_둔다() throws Exception {
    String token =
        store.issue(new Grant(7L, StepUpAction.PAYMENT_METHOD_DELETE, "12", "session-a", 3L));
    String other = store.issue(new Grant(7L, StepUpAction.USER_WITHDRAW, null, "session-a", 3L));

    assertThat(token).matches("^[A-Za-z0-9_-]{43}$").isNotEqualTo(other);
    ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
    verify(values, org.mockito.Mockito.times(2))
        .set(
            key.capture(), value.capture(), org.mockito.ArgumentMatchers.eq(Duration.ofMinutes(5)));

    String expectedKey =
        "passkey:stepup-token:"
            + HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(token.getBytes(StandardCharsets.UTF_8)));
    assertThat(key.getAllValues().get(0)).isEqualTo(expectedKey).doesNotContain(token);
    assertThat(StepUpTokenStore.key(token)).isEqualTo(expectedKey);
    // 무엇을 승인했는지와 인증에 쓴 패스키가 함께 저장된다. 토큰 자체는 값에도 없다.
    assertThat(value.getAllValues().get(0))
        .contains("\"userId\":7")
        .contains("\"action\":\"PAYMENT_METHOD_DELETE\"")
        .contains("\"targetId\":\"12\"")
        .contains("\"sessionId\":\"session-a\"")
        .contains("\"passkeyId\":3")
        .doesNotContain(token);
  }

  @Test
  void 발급한_토큰을_꺼내면_승인_내용이_그대로_나오고_Redis에서_지운다() {
    Grant grant = new Grant(7L, StepUpAction.PASSKEY_DELETE, "5", "session-a", 3L);
    String token = store.issue(grant);
    ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
    verify(values).set(anyString(), value.capture(), any(Duration.class));
    given(values.getAndDelete(StepUpTokenStore.key(token))).willReturn(value.getValue());

    assertThat(store.consume(token)).contains(grant);
    verify(values).getAndDelete(StepUpTokenStore.key(token));
  }

  @Test
  void 없는_토큰과_해석하지_못하는_기록은_없는_것으로_본다() {
    assertThat(store.consume("a".repeat(43))).isEmpty();

    given(values.getAndDelete(anyString())).willReturn("not-json");
    assertThat(store.consume("a".repeat(43))).isEmpty();

    given(values.getAndDelete(anyString()))
        .willReturn("{\"userId\":7,\"action\":\"USER_WITHDRAW\"}");
    assertThat(store.consume("a".repeat(43))).as("passkeyId 가 없는 기록").isEmpty();

    given(values.getAndDelete(anyString()))
        .willReturn("{\"userId\":7,\"action\":\"USER_WITHDRAW\",\"authTime\":1,\"passkeyId\":3}");
    assertThat(store.consume("a".repeat(43))).as("세션 식별자가 없는 기록").isEmpty();

    given(values.getAndDelete(anyString()))
        .willReturn(
            "{\"userId\":7,\"action\":\"NO_SUCH_ACTION\",\"sessionId\":\"s\",\"passkeyId\":3}");
    assertThat(store.consume("a".repeat(43))).as("모르는 action").isEmpty();
  }

  @Test
  void Redis에_쓰지_못하면_발급하지_않고_닫는다() {
    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(values)
        .set(anyString(), anyString(), any(Duration.class));

    assertStoreUnavailable(
        () -> store.issue(new Grant(7L, StepUpAction.USER_WITHDRAW, null, "session-a", 3L)));
  }

  @Test
  void Redis를_읽지_못하면_통과시키지_않고_닫는다() {
    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(values)
        .getAndDelete(anyString());
    assertStoreUnavailable(() -> store.consume("a".repeat(43)));

    willThrow(new QueryTimeoutException("timeout")).given(values).getAndDelete(anyString());
    assertStoreUnavailable(() -> store.consume("a".repeat(43)));
  }

  private static void assertStoreUnavailable(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PasskeyErrorCode.STORE_UNAVAILABLE);
  }
}
