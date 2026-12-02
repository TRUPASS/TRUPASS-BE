package com.trupass.core.domain.passkey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.service.PasskeyChallengeStore.Gate;
import com.trupass.core.domain.passkey.service.PasskeyChallengeStore.Registration;
import com.trupass.core.domain.passkey.service.PasskeyChallengeStore.StepUp;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.PasskeyTestProperties;
import java.time.Duration;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class PasskeyChallengeStoreTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final PasskeyChallengeStore store;

  PasskeyChallengeStoreTest() {
    given(redis.opsForValue()).willReturn(values);
    store = new PasskeyChallengeStore(redis, PasskeyTestProperties.properties());
  }

  @Test
  void 등록_challenge는_사용자별_키에_설정한_수명만큼_두고_꺼내면서_지운다() {
    Registration registration =
        new Registration("Y2hhbGxlbmdl", "aGFuZGxl", "session-a", Gate.STEP_UP);

    store.saveRegistration(7L, registration);

    ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
    verify(values).set(eq("passkey:reg-challenge:7"), value.capture(), eq(Duration.ofMinutes(5)));
    given(values.getAndDelete("passkey:reg-challenge:7")).willReturn(value.getValue());
    assertThat(store.takeRegistration(7L)).contains(registration);
    assertThat(store.takeRegistration(8L)).isEmpty();
  }

  @Test
  void 재확인_challenge는_사용자별_키에_설정한_수명만큼_두고_꺼내면서_지운다() {
    StepUp stepUp =
        new StepUp("Y2hhbGxlbmdl", StepUpAction.PAYMENT_METHOD_DELETE, "12", "session-a");

    store.saveStepUp(7L, stepUp);

    ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
    verify(values)
        .set(eq("passkey:stepup-challenge:7"), value.capture(), eq(Duration.ofMinutes(5)));
    given(values.getAndDelete("passkey:stepup-challenge:7")).willReturn(value.getValue());
    assertThat(store.takeStepUp(7L)).contains(stepUp);
    assertThat(store.takeStepUp(8L)).isEmpty();
  }

  @Test
  void 해석하지_못하거나_필드가_빠진_기록은_없는_것으로_본다() {
    given(values.getAndDelete(anyString())).willReturn("not-json");
    assertThat(store.takeRegistration(7L)).isEmpty();
    assertThat(store.takeStepUp(7L)).isEmpty();

    given(values.getAndDelete(anyString())).willReturn("{\"challenge\":\"Y2hhbGxlbmdl\"}");
    assertThat(store.takeRegistration(7L)).as("userHandle · gate 가 없다").isEmpty();
    assertThat(store.takeStepUp(7L)).as("action 이 없다").isEmpty();

    // 세션 식별자를 넣기 전 형식(authTime)으로 남은 기록은 어느 세션의 것인지 알 수 없다
    given(values.getAndDelete(anyString()))
        .willReturn(
            "{\"challenge\":\"Y2hhbGxlbmdl\",\"userHandle\":\"aGFuZGxl\",\"authTime\":1000,"
                + "\"gate\":\"RECENT_LOGIN\",\"action\":\"USER_WITHDRAW\"}");
    assertThat(store.takeRegistration(7L)).as("sessionId 가 없다").isEmpty();
    assertThat(store.takeStepUp(7L)).as("sessionId 가 없다").isEmpty();
  }

  @Test
  void Redis에_쓰지_못하면_challenge를_주지_않고_닫는다() {
    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(values)
        .set(anyString(), anyString(), any(Duration.class));

    assertStoreUnavailable(() ->
        store.saveRegistration(
            7L, new Registration("Y2hhbGxlbmdl", "aGFuZGxl", "session-a", Gate.RECENT_LOGIN)));
    assertStoreUnavailable(() ->
        store.saveStepUp(
            7L, new StepUp("Y2hhbGxlbmdl", StepUpAction.USER_WITHDRAW, null, "session-a")));
  }

  @Test
  void Redis를_읽지_못하면_통과시키지_않고_닫는다() {
    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(values)
        .getAndDelete(anyString());

    assertStoreUnavailable(() -> store.takeRegistration(7L));
    assertStoreUnavailable(() -> store.takeStepUp(7L));
  }

  @Test
  void 모두_지우기는_두_키를_지우고_Redis가_실패해도_넘어간다() {
    store.discardAll(7L);
    verify(redis).delete(List.of("passkey:reg-challenge:7", "passkey:stepup-challenge:7"));

    willThrow(new RedisConnectionFailureException("connection refused"))
        .given(redis)
        .delete(anyCollection());
    assertThatCode(() -> store.discardAll(7L)).doesNotThrowAnyException();
  }

  @Test
  void 저장된_challenge_문자열이_깨져_있으면_없는_것으로_본다() {
    assertThat(PasskeyChallengeStore.challengeBytes("AQID")).containsExactly(1, 2, 3);
    assertThatThrownBy(() -> PasskeyChallengeStore.challengeBytes("@@@"))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PasskeyErrorCode.CHALLENGE_NOT_FOUND);
  }

  private static void assertStoreUnavailable(ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PasskeyErrorCode.STORE_UNAVAILABLE);
  }
}
