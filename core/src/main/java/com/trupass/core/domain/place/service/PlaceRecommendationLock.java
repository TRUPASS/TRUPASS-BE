package com.trupass.core.domain.place.service;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 같은 검색 버전에 장소 추천을 한 번에 하나만 만들게 한다. 두 번 누르거나 탭 두 개에서 동시에 보내면 뒤의 요청은 웹 검색 · AI를 다시 돌리지 않고 하루 횟수도 쓰지
 * 않은 채 {@code PLACE409_1}을 받는다.
 *
 * <p>키는 {@code place:busy:{searchVersionId}}이고 값은 요청마다 다른 토큰이다. 추천 한 번은 길어야 1분 안팎이라 {@link
 * #TTL}(2분) 뒤에는 저절로 풀린다(서버가 중간에 죽어도 막히지 않는다). 풀 때는 내가 건 잠금일 때만 지운다. Redis 장애 때는 잠그지 않고
 * 통과시킨다(fail-open, 하루 횟수 제한과 같다). 그래도 같은 번호로 저장하면 DB 유일 제약이 막는다.
 */
@Component
class PlaceRecommendationLock {
  static final Duration TTL = Duration.ofMinutes(2);
  private static final String KEY_PREFIX = "place:busy:";
  private static final RedisScript<Long> RELEASE =
      new DefaultRedisScript<>(
          "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1])"
              + " else return 0 end",
          Long.class);
  private static final Logger log = LoggerFactory.getLogger(PlaceRecommendationLock.class);

  /**
   * 건 잠금(또는 Redis 장애로 잠갔는지 모른 채 통과시킨 잠금). 어느 쪽이든 풀 때는 같은 토큰으로 "내 잠금이면 지우기"를 한다. 시간 초과로 답을 못 받았지만
   * Redis에서는 SET이 실행된 경우에도 내 잠금이 남아 다음 요청을 막지 않게 하려는 것이다.
   */
  record Held(String key, String token) {}

  private final StringRedisTemplate redis;

  PlaceRecommendationLock(StringRedisTemplate redis) {
    this.redis = redis;
  }

  /** 잠근다. 다른 요청이 이미 잡고 있으면 빈 값. */
  Optional<Held> tryLock(Long searchVersionId) {
    String key = KEY_PREFIX + searchVersionId;
    String token = UUID.randomUUID().toString();
    try {
      Boolean locked = redis.opsForValue().setIfAbsent(key, token, TTL);
      return Boolean.TRUE.equals(locked) ? Optional.of(new Held(key, token)) : Optional.empty();
    } catch (DataAccessException e) {
      // 시간 초과라면 SET이 Redis에서 실행됐을 수도 있다. 같은 토큰을 들고 통과시켜 끝날 때 지운다.
      log.warn("장소 추천 잠금을 Redis에 걸지 못해 통과시킨다. key={}, cause={}", key, e.toString());
      return Optional.of(new Held(key, token));
    }
  }

  /** 내 토큰일 때만 지운다(다른 요청이 TTL 뒤에 새로 건 잠금은 건드리지 않는다). */
  void unlock(Held held) {
    try {
      redis.execute(RELEASE, List.of(held.key()), held.token());
    } catch (DataAccessException e) {
      // TTL이 지나면 풀린다.
      log.warn("장소 추천 잠금을 풀지 못했다. key={}, cause={}", held.key(), e.toString());
    }
  }
}
