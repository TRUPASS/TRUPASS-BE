package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendation;
import com.trupass.core.domain.place.entity.enums.PlaceSelectedBy;
import com.trupass.core.domain.search.service.SelectedStayFinder.SelectedStay;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 동시에 들어온 요청을 실제 DB · Redis로 본다: 후기 다시 찾기 차례 잡기, 후기 바꾸기의 행 잠금, 같은 버전 추천 잠금. 흐름 테스트는 요청이 하나씩 끝나서 이
 * 경합을 만들지 못한다.
 */
@SpringBootTest
@Testcontainers
class PlaceRecommendationStoreTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired PlaceRecommendationStore store;
  @Autowired PlaceRecommendationLock lock;
  @Autowired JdbcTemplate jdbc;
  @Autowired StringRedisTemplate redisTemplate;

  private long recommendationId;
  private long versionId;
  private long stayId;
  private long item1;
  private long item2;

  /** 끝난 검색 하나와 그 추천(장소 2곳)을 바로 넣는다. 후기를 다시 찾을 시각은 1분 전이다. */
  @BeforeEach
  void setUp() {
    String sub = "store-" + System.nanoTime();
    Timestamp now = Timestamp.from(Instant.now());
    long userId =
        jdbc.queryForObject(
            """
            INSERT INTO users (google_sub, email, name, created_at, updated_at, last_login_at)
            VALUES (?, ?, '확인', ?, ?, ?) RETURNING id
            """,
            Long.class,
            sub,
            sub + "@example.com",
            now,
            now,
            now);
    long searchId =
        jdbc.queryForObject(
            "INSERT INTO searches (user_id, latest_version_no, created_at, updated_at)"
                + " VALUES (?, 1, ?, ?) RETURNING id",
            Long.class,
            userId,
            now,
            now);
    versionId =
        jdbc.queryForObject(
            """
            INSERT INTO search_versions (search_id, user_id, version_no, status, progress_step,
              flight_sentence, stay_sentence, experience_sentence, destination_city_code,
              started_at, completed_at)
            VALUES (?, ?, 1, 'COMPLETED', 'SUMMARY', '도쿄', '', '', 'TYO', ?, ?) RETURNING id
            """,
            Long.class,
            searchId,
            userId,
            now,
            now);
    stayId =
        jdbc.queryForObject(
            """
            INSERT INTO search_stay_offers (search_version_id, candidate_key, source, hotel_id,
              external_offer_id, hotel_name, latitude, longitude, nights, price_amount,
              price_currency, price_krw, fetched_at)
            VALUES (?, 'S1', 'liteapi', 'lp-1', 'ext', '우에노 스테이 인', 35.7126, 139.7792, 2,
              300000, 'KRW', 300000, ?)
            RETURNING id
            """,
            Long.class,
            versionId,
            now);
    recommendationId =
        jdbc.queryForObject(
            """
            INSERT INTO place_recommendations (search_version_id, recommendation_no, stay_offer_id,
              hotel_name, latitude, longitude, city_code, selected_by, engine, data_release,
              created_at, review_failures, reviews_expire_at)
            VALUES (?, 1, ?, '우에노 스테이 인', 35.7126, 139.7792, 'TYO', 'RULE', 'mock',
              '2026-11-18.0', ?, 0, ?)
            RETURNING id
            """,
            Long.class,
            versionId,
            stayId,
            now,
            Timestamp.from(Instant.now().minus(1, ChronoUnit.MINUTES)));
    item1 = item(1, "国立西洋美術館");
    item2 = item(2, "上野動物園");
  }

  @Test
  void 숙소_좌표가_없으면_스냅샷에_null로_적고_읽을_때도_null이다() {
    Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
    SelectedStay noLocation =
        new SelectedStay(1L, 1, versionId, "TYO", "미술관", stayId, "우에노 스테이 인", null, null, null);

    store.save(noLocation, null, emptyResult(), now, now.plus(Duration.ofDays(1)));

    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT latitude, longitude FROM place_recommendations"
                + " WHERE search_version_id = ? AND recommendation_no = 2",
            versionId);
    assertThat(row.get("latitude")).isNull();
    assertThat(row.get("longitude")).isNull();
    PlaceRecommendation latest = store.latest(versionId).orElseThrow().recommendation();
    assertThat(latest.getRecommendationNo()).isEqualTo(2);
    assertThat(latest.getLatitude()).isNull();
    assertThat(latest.getLongitude()).isNull();
  }

  @Test
  void 후기를_다시_찾을_차례는_한_요청만_잡고_맡은_시간이_지나면_다른_요청이_이어받는다() {
    Instant now = Instant.now();
    Instant claimUntil = now.plus(Duration.ofMinutes(2));

    // 두 요청이 모두 "지났다"고 본 상태에서 차례를 잡으려 한다
    assertThat(store.claimReviewRefresh(recommendationId, now, claimUntil)).isTrue();
    assertThat(store.claimReviewRefresh(recommendationId, now, claimUntil)).isFalse();
    // 다시 찾던 요청이 끝내지 못하고 맡은 시간이 지나면 다른 요청이 이어받는다
    Instant later = claimUntil.plusSeconds(1);
    assertThat(store.claimReviewRefresh(recommendationId, later, later.plus(Duration.ofMinutes(2))))
        .isTrue();
  }

  @Test
  void 같은_추천의_후기를_동시에_바꿔도_행_잠금으로_차례로_바뀌어_유일_제약에_걸리지_않는다() throws Exception {
    CountDownLatch insideFirst = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    // 첫 요청은 지우기까지 하고 넣기 직전에 멈춘다(행 잠금을 쥔 채, 커밋 전)
    Map<Long, List<PlaceResDTO.Review>> first =
        new LinkedHashMap<>(reviews("A")) {
          @Override
          public void forEach(BiConsumer<? super Long, ? super List<PlaceResDTO.Review>> action) {
            insideFirst.countDown();
            await(release);
            super.forEach(action);
          }
        };
    Instant now = Instant.now();
    Instant expireAt = now.plus(Duration.ofDays(1));
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> a =
          pool.submit(() -> store.replaceReviews(recommendationId, first, 0, now, expireAt));
      assertThat(insideFirst.await(10, TimeUnit.SECONDS)).isTrue();
      Future<?> b =
          pool.submit(() -> store.replaceReviews(recommendationId, reviews("B"), 0, now, expireAt));
      // 두 번째 요청이 행 잠금을 기다리는 것을 확인한 뒤 첫 요청을 풀어 준다
      awaitLockWaiter();
      release.countDown();

      a.get(20, TimeUnit.SECONDS);
      b.get(20, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
    assertThat(
            jdbc.queryForList(
                "SELECT title FROM place_recommendation_reviews WHERE item_id IN (?, ?)"
                    + " ORDER BY item_id, position",
                String.class,
                item1,
                item2))
        .containsExactly("B-1", "B-2");
  }

  @Test
  void 추천_잠금은_건_요청만_풀고_다른_요청이_새로_건_잠금은_건드리지_않는다() {
    PlaceRecommendationLock.Held held = lock.tryLock(recommendationId).orElseThrow();
    assertThat(lock.tryLock(recommendationId)).isEmpty();

    // TTL이 지나 다른 요청이 새로 잡은 상황
    redisTemplate.opsForValue().set(held.key(), "someone-else");
    lock.unlock(held);
    assertThat(redisTemplate.opsForValue().get(held.key())).isEqualTo("someone-else");

    redisTemplate.delete(held.key());
    PlaceRecommendationLock.Held again = lock.tryLock(recommendationId).orElseThrow();
    lock.unlock(again);
    assertThat(redisTemplate.hasKey(held.key())).isFalse();
  }

  private long item(int no, String name) {
    return jdbc.queryForObject(
        """
        INSERT INTO place_recommendation_items (recommendation_id, group_key, display_no, name,
          latitude, longitude, distance_meters)
        VALUES (?, 'sight', ?, ?, 35.71, 139.77, 500) RETURNING id
        """,
        Long.class,
        recommendationId,
        no,
        name);
  }

  private Map<Long, List<PlaceResDTO.Review>> reviews(String tag) {
    Map<Long, List<PlaceResDTO.Review>> reviews = new LinkedHashMap<>();
    reviews.put(item1, List.of(review(tag + "-1")));
    reviews.put(item2, List.of(review(tag + "-2")));
    return reviews;
  }

  private static PlaceResDTO.Review review(String title) {
    return new PlaceResDTO.Review(
        "https://blog.example/" + title, title, "blog.example", null, null, null);
  }

  /** 다른 요청이 행 잠금을 기다리기 시작할 때까지(최대 10초). */
  private void awaitLockWaiter() throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      Integer waiting =
          jdbc.queryForObject(
              "SELECT count(*) FROM pg_stat_activity"
                  + " WHERE datname = current_database() AND wait_event_type = 'Lock'",
              Integer.class);
      if (waiting != null && waiting > 0) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("second replaceReviews never waited for the row lock");
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new AssertionError("latch timed out");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  private static PlaceSearchService.Result emptyResult() {
    return new PlaceSearchService.Result(
        "mock",
        List.of("mock"),
        "TYO",
        "上野",
        null,
        "미술관",
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        PlaceSelectedBy.RULE,
        null,
        null,
        List.of(),
        0,
        "2026-11-18.0",
        null);
  }
}
