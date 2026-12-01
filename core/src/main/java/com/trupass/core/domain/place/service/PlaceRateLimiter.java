package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 사용자별 하루 장소 추천 수를 센다. 추천 한 번이 웹 검색 여러 번과 AI 한 번, 후기 검색을 장소 수만큼 부르기 때문에 비용을 막으려는 것이다.
 *
 * <p>키는 {@code place:rate:{userId}:{yyyyMMdd}}(한국 날짜)이고 처음 셀 때 2일 TTL을 건다. Redis 장애 때는 세지 않고 통과시킨다
 * (fail-open, 검색 횟수 제한과 같다).
 */
@Component
class PlaceRateLimiter {
  private static final Logger log = LoggerFactory.getLogger(PlaceRateLimiter.class);
  private static final String KEY_PREFIX = "place:rate:";
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
  private static final Duration TTL = Duration.ofDays(2);

  private final StringRedisTemplate redis;
  private final Clock clock;
  private final int dailyLimit;

  PlaceRateLimiter(StringRedisTemplate redis, Clock clock, TrupassProperties properties) {
    this.redis = redis;
    this.clock = clock;
    this.dailyLimit = properties.places().dailyLimit();
  }

  /** 오늘 장소 추천 수를 하나 올린다. 한도를 넘으면 {@code PLACE429_1}. */
  void acquire(Long userId) {
    if (dailyLimit <= 0) {
      return;
    }
    String key = key(userId, LocalDate.now(clock.withZone(SEOUL)));
    Long count;
    try {
      count = redis.opsForValue().increment(key);
      if (count != null && count == 1L) {
        redis.expire(key, TTL);
      }
    } catch (DataAccessException e) {
      log.warn("장소 추천 횟수를 Redis에서 세지 못해 통과시킨다. userId={}, cause={}", userId, e.toString());
      return;
    }
    if (count != null && count > dailyLimit) {
      throw new GeneralException(PlaceErrorCode.RATE_LIMITED);
    }
  }

  static String key(Long userId, LocalDate day) {
    return KEY_PREFIX + userId + ":" + DAY.format(day);
  }
}
