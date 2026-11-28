package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.exception.SearchErrorCode;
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
 * 사용자별 하루 검색 수를 센다. 검색 한 번이 항공·숙소 API와 AI를 여러 번 부르기 때문에 비용을 막으려는 것이다.
 *
 * <p>키는 {@code search:rate:{userId}:{yyyyMMdd}}(한국 날짜), 값은 그날 시작한 검색 수다. 처음 셀 때 2일 TTL을 건다. 날짜가 키에
 * 들어 있어서 TTL은 청소용이다.
 *
 * <p>Redis 장애 때는 세지 않고 통과시킨다(fail-open). 검색 자체를 막는 것보다 비용이 조금 새는 쪽이 낫다. 한 사람이 동시에 하나만 돌릴 수 있다는 DB
 * 제약은 그대로 남는다.
 */
@Component
public class SearchRateLimiter {
  private static final Logger log = LoggerFactory.getLogger(SearchRateLimiter.class);
  private static final String KEY_PREFIX = "search:rate:";
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
  private static final Duration TTL = Duration.ofDays(2);

  private final StringRedisTemplate redis;
  private final Clock clock;
  private final int dailyLimit;

  public SearchRateLimiter(StringRedisTemplate redis, Clock clock, TrupassProperties properties) {
    this.redis = redis;
    this.clock = clock;
    this.dailyLimit = properties.search().dailyLimit();
  }

  /** 오늘 검색 수를 하나 올린다. 한도를 넘으면 {@code SEARCH429_1}. */
  public void acquire(Long userId) {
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
      log.warn("검색 횟수를 Redis에서 세지 못해 통과시킨다. userId={}, cause={}", userId, e.toString());
      return;
    }
    if (count != null && count > dailyLimit) {
      throw new GeneralException(SearchErrorCode.SEARCH_RATE_LIMITED);
    }
  }

  static String key(Long userId, LocalDate day) {
    return KEY_PREFIX + userId + ":" + DAY.format(day);
  }
}
