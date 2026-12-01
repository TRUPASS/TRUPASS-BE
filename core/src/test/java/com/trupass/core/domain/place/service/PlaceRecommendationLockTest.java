package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

/** Redis 장애 때의 잠금. 실제 Redis로 잠금 · 풀기는 PlaceRecommendationStoreTest가 본다. */
class PlaceRecommendationLockTest {
  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
  private final PlaceRecommendationLock lock = new PlaceRecommendationLock(redis);

  @Test
  void 잠그다_시간이_넘으면_통과시키되_토큰을_들고_있다가_끝날_때_내_잠금이면_지운다() {
    given(redis.opsForValue()).willReturn(values);
    given(values.setIfAbsent(eq("place:busy:10"), anyString(), eq(Duration.ofMinutes(2))))
        .willThrow(new QueryTimeoutException("timed out"));

    PlaceRecommendationLock.Held held = lock.tryLock(10L).orElseThrow();
    assertThat(held.token()).isNotBlank();

    lock.unlock(held);
    // SET이 Redis에서 실행됐을 수도 있으니 같은 토큰으로 "내 잠금이면 지우기"를 한다
    verify(redis)
        .execute(
            org.mockito.ArgumentMatchers.<RedisScript<Long>>any(),
            eq(List.of("place:busy:10")),
            eq(held.token()));
  }

  @Test
  void 풀다가_Redis가_실패해도_요청을_실패로_돌리지_않는다() {
    given(redis.execute(org.mockito.ArgumentMatchers.<RedisScript<Long>>any(), anyList(), any()))
        .willThrow(new RedisConnectionFailureException("down"));

    assertThatCode(() -> lock.unlock(new PlaceRecommendationLock.Held("place:busy:10", "t")))
        .doesNotThrowAnyException();
  }
}
