package com.trupass.core.domain.search.repository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 유료 검색 공급사의 응답 캐시와 호출 한도. 외부 호출과 같은 트랜잭션에 묶이지 않게 문장마다 바로 커밋한다. */
@Repository
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class SearchProviderCallRepository {
  static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy-MM");
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
  private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH");

  /** 유효기간이 지난 행을 지우는 간격. 새 호출이 없어도 지난 행이 남지 않게 조회 때 이 간격으로 한 번씩 지운다. */
  static final Duration PURGE_INTERVAL = Duration.ofHours(1);

  private final JdbcClient jdbc;
  private final Clock clock;
  private final ConcurrentMap<String, Instant> lastPurge = new ConcurrentHashMap<>();

  public SearchProviderCallRepository(JdbcTemplate jdbcTemplate, Clock clock) {
    this.jdbc = JdbcClient.create(jdbcTemplate);
    this.clock = clock;
  }

  /**
   * 유효기간 안에 저장한 응답. 없거나 지났으면 비어 있다. 같은 공급사의 지난 행은 {@link #PURGE_INTERVAL}마다 한 번 여기서도 지운다(새 호출이 없어
   * {@link #save}가 돌지 않아도 유효기간 뒤에는 남지 않게).
   */
  public Optional<CachedResponse> find(Policy policy, String requestKey) {
    Instant now = clock.instant();
    Instant cutoff = now.minus(policy.cacheTtl());
    purgeExpired(policy, now, cutoff);
    return jdbc.sql(
            """
            SELECT payload, fetched_at FROM search_provider_responses
            WHERE provider = :provider AND request_key = :key AND fetched_at > :cutoff
            """)
        .param("provider", policy.provider())
        .param("key", requestKey)
        .param("cutoff", utc(cutoff))
        .query((rs, n) ->
            new CachedResponse(
                rs.getString("payload"),
                rs.getObject("fetched_at", OffsetDateTime.class).toInstant()))
        .optional();
  }

  private void purgeExpired(Policy policy, Instant now, Instant cutoff) {
    Instant last = lastPurge.get(policy.provider());
    if (last != null && last.plus(PURGE_INTERVAL).isAfter(now)) {
      return;
    }
    if (last == null
        ? lastPurge.putIfAbsent(policy.provider(), now) != null
        : !lastPurge.replace(policy.provider(), last, now)) {
      return; // 다른 요청이 막 지웠다
    }
    deleteExpired(policy.provider(), cutoff);
  }

  private void deleteExpired(String provider, Instant cutoff) {
    jdbc.sql(
            "DELETE FROM search_provider_responses WHERE provider = :provider AND fetched_at <="
                + " :cutoff")
        .param("provider", provider)
        .param("cutoff", utc(cutoff))
        .update();
  }

  /** 응답을 지금 시각으로 저장한다. 같은 키는 덮어쓰고, 유효기간이 지난 같은 공급사 행은 지운다. */
  public void save(Policy policy, String requestKey, String payload) {
    Instant now = clock.instant();
    jdbc.sql(
            """
            INSERT INTO search_provider_responses (provider, request_key, payload, fetched_at)
            VALUES (:provider, :key, :payload, :now)
            ON CONFLICT (provider, request_key)
            DO UPDATE SET payload = EXCLUDED.payload, fetched_at = EXCLUDED.fetched_at
            """)
        .param("provider", policy.provider())
        .param("key", requestKey)
        .param("payload", payload)
        .param("now", utc(now))
        .update();
    deleteExpired(policy.provider(), now.minus(policy.cacheTtl()));
  }

  /**
   * 한도 안이면 1회를 잡고 잡은 뒤의 사용량을 준다. 한도 중 하나라도 0 이하이거나 찼으면 비어 있다. 기간 키는 같은 길이의 숫자 문자열이라 크기로 비교할 수 있다.
   * 경계에서 늦게 도착한 이전 기간의 예약은 더 최근 기간에 센다.
   */
  public Optional<Usage> reserve(Policy policy) {
    if (policy.totalLimit() <= 0
        || policy.monthlyLimit() <= 0
        || policy.dailyLimit() <= 0
        || policy.hourlyLimit() <= 0) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    ZonedDateTime kst = now.atZone(KST);
    return jdbc.sql(
            """
            INSERT INTO search_provider_budgets AS b
                (provider, total_used, month_key, month_used, day_key, day_used, hour_key, hour_used,
                 updated_at)
            VALUES (:provider, 1, :month, 1, :day, 1, :hour, 1, :now)
            ON CONFLICT (provider) DO UPDATE SET
                total_used = b.total_used + 1,
                month_key = GREATEST(b.month_key, EXCLUDED.month_key),
                month_used = CASE WHEN EXCLUDED.month_key > b.month_key THEN 1 ELSE b.month_used + 1 END,
                day_key = GREATEST(b.day_key, EXCLUDED.day_key),
                day_used = CASE WHEN EXCLUDED.day_key > b.day_key THEN 1 ELSE b.day_used + 1 END,
                hour_key = GREATEST(b.hour_key, EXCLUDED.hour_key),
                hour_used = CASE WHEN EXCLUDED.hour_key > b.hour_key THEN 1 ELSE b.hour_used + 1 END,
                updated_at = EXCLUDED.updated_at
            WHERE b.total_used < :totalLimit
              AND (EXCLUDED.month_key > b.month_key OR b.month_used < :monthlyLimit)
              AND (EXCLUDED.day_key > b.day_key OR b.day_used < :dailyLimit)
              AND (EXCLUDED.hour_key > b.hour_key OR b.hour_used < :hourlyLimit)
            RETURNING total_used, month_used, day_used, hour_used
            """)
        .param("provider", policy.provider())
        .param("month", MONTH.format(kst))
        .param("day", DAY.format(kst))
        .param("hour", HOUR.format(kst))
        .param("now", utc(now))
        .param("totalLimit", policy.totalLimit())
        .param("monthlyLimit", policy.monthlyLimit())
        .param("dailyLimit", policy.dailyLimit())
        .param("hourlyLimit", policy.hourlyLimit())
        .query((rs, n) ->
            new Usage(
                rs.getInt("total_used"),
                rs.getInt("month_used"),
                rs.getInt("day_used"),
                rs.getInt("hour_used")))
        .optional();
  }

  private static OffsetDateTime utc(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  /**
   * 공급사별 캐시 유효기간과 한도. 쓰지 않는 기간 한도는 Integer.MAX_VALUE다.
   *
   * @param provider 공급사 키(예: {@code ignav}). 32자 이하다.
   * @param cacheTtl 같은 조건의 응답을 다시 쓰는 시간. 0보다 커야 한다.
   * @param totalLimit 지금까지 부를 수 있는 전체 횟수.
   * @param monthlyLimit 한 달(한국 시간)에 부를 수 있는 횟수.
   * @param dailyLimit 하루(한국 시간)에 부를 수 있는 횟수.
   * @param hourlyLimit 한 시간에 부를 수 있는 횟수.
   */
  public record Policy(
      String provider,
      Duration cacheTtl,
      int totalLimit,
      int monthlyLimit,
      int dailyLimit,
      int hourlyLimit) {
    public Policy {
      if (provider == null || provider.isBlank() || provider.length() > 32) {
        throw new IllegalArgumentException("provider must be 1..32 chars: " + provider);
      }
      if (cacheTtl == null || cacheTtl.isZero() || cacheTtl.isNegative()) {
        throw new IllegalArgumentException("cacheTtl must be positive: " + cacheTtl);
      }
    }
  }

  /** 저장한 응답(JSON)과 그 응답을 받은 시각. */
  public record CachedResponse(String payload, Instant fetchedAt) {}

  /** 1회를 잡은 뒤의 사용량. 기간이 바뀌었으면 그 기간은 1부터 센다. */
  public record Usage(int total, int monthly, int daily, int hourly) {}
}
