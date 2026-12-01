package com.trupass.core.domain.search.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Usage;
import com.trupass.core.domain.search.service.SearchProviderResponseCleaner;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 유료 공급사 응답 캐시·호출 한도를 실제 Postgres로 본다. 기간 키는 한국 시간이다. */
@SpringBootTest
@Testcontainers
class SearchProviderCallRepositoryTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired JdbcTemplate jdbc;

  private MutableClock clock;
  private SearchProviderCallRepository repository;
  private String provider;

  @BeforeEach
  void setUp() {
    clock = new MutableClock(Instant.parse("2026-12-01T00:10:00Z"));
    repository = new SearchProviderCallRepository(jdbc, clock);
    provider = "t" + System.nanoTime();
  }

  private Policy policy(int total, int monthly, int daily, int hourly) {
    return new Policy(provider, Duration.ofHours(6), total, monthly, daily, hourly);
  }

  private Policy daily(int daily) {
    return policy(Integer.MAX_VALUE, Integer.MAX_VALUE, daily, Integer.MAX_VALUE);
  }

  @Test
  void 한도까지만_예약된다() {
    Policy policy = daily(3);

    assertThat(repository.reserve(policy)).contains(new Usage(1, 1, 1, 1));
    assertThat(repository.reserve(policy)).contains(new Usage(2, 2, 2, 2));
    assertThat(repository.reserve(policy)).contains(new Usage(3, 3, 3, 3));
    assertThat(repository.reserve(policy)).isEmpty();
  }

  @Test
  void 한국_시간_자정에_하루가_바뀐다() {
    Policy policy = daily(1);
    clock.set(Instant.parse("2026-12-01T14:59:00Z"));

    assertThat(repository.reserve(policy)).isPresent();
    assertThat(repository.reserve(policy)).isEmpty();

    clock.set(Instant.parse("2026-12-01T15:00:00Z"));
    Optional<Usage> next = repository.reserve(policy);
    assertThat(next).isPresent();
    assertThat(next.get().daily()).isEqualTo(1);
    assertThat(next.get().total()).isEqualTo(2);
  }

  @Test
  void 시간이_바뀌면_시간_한도가_다시_찬다() {
    Policy policy = policy(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, 1);
    clock.set(Instant.parse("2026-12-01T00:10:00Z"));
    assertThat(repository.reserve(policy)).isPresent();

    clock.set(Instant.parse("2026-12-01T00:50:00Z"));
    assertThat(repository.reserve(policy)).isEmpty();

    clock.set(Instant.parse("2026-12-01T01:00:00Z"));
    assertThat(repository.reserve(policy)).isPresent();
  }

  @Test
  void 경계에서_늦게_온_이전_기간_예약은_최근_기간_한도를_다시_열지_않는다() {
    Policy policy = policy(Integer.MAX_VALUE, 1, 1, 1);
    // 한국 시간으로 2027-01-01 00:00이다. 새 달·새 날·새 시간의 한도를 모두 쓴다.
    clock.set(Instant.parse("2026-12-31T15:00:00Z"));
    assertThat(repository.reserve(policy)).isPresent();

    // 그보다 앞서 키를 계산한 요청이 늦게 도착한 것과 같다.
    clock.set(Instant.parse("2026-12-31T14:59:59Z"));
    assertThat(repository.reserve(policy)).isEmpty();

    clock.set(Instant.parse("2026-12-31T15:10:00Z"));
    assertThat(repository.reserve(policy)).isEmpty();
    String keys =
        jdbc.queryForObject(
            "SELECT month_key || '|' || day_key || '|' || hour_key FROM search_provider_budgets"
                + " WHERE provider = ?",
            String.class,
            provider);
    assertThat(keys).isEqualTo("2027-01|2027-01-01|2027-01-01T00");
  }

  @Test
  void 늦게_온_이전_기간_예약은_최근_기간에_센다() {
    Policy policy = policy(Integer.MAX_VALUE, 5, 5, 5);
    clock.set(Instant.parse("2026-12-31T15:00:00Z"));
    assertThat(repository.reserve(policy)).contains(new Usage(1, 1, 1, 1));

    clock.set(Instant.parse("2026-12-31T14:59:59Z"));
    assertThat(repository.reserve(policy)).contains(new Usage(2, 2, 2, 2));
  }

  @Test
  void 달이_바뀌면_월_한도가_다시_찬다() {
    Policy policy = policy(Integer.MAX_VALUE, 1, Integer.MAX_VALUE, Integer.MAX_VALUE);
    clock.set(Instant.parse("2026-12-31T14:30:00Z"));

    assertThat(repository.reserve(policy)).isPresent();
    assertThat(repository.reserve(policy)).isEmpty();

    // 한국 시간으로 2027-01-01 00:30이다.
    clock.set(Instant.parse("2026-12-31T15:30:00Z"));
    Optional<Usage> january = repository.reserve(policy);
    assertThat(january).isPresent();
    assertThat(january.get().monthly()).isEqualTo(1);
  }

  @Test
  void 전체_한도는_다시_차지_않는다() {
    Policy policy = policy(2, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);

    assertThat(repository.reserve(policy)).isPresent();
    assertThat(repository.reserve(policy)).isPresent();

    clock.advance(Duration.ofDays(1));
    assertThat(repository.reserve(policy)).isEmpty();
  }

  @Test
  void 동시에_예약해도_한도를_넘지_않는다() throws Exception {
    Policy policy = daily(10);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Optional<Usage>>> futures = new ArrayList<>();

    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 50; i++) {
        futures.add(
            pool.submit(() -> {
              start.await();
              return repository.reserve(policy);
            }));
      }
      start.countDown();
      int present = 0;
      for (Future<Optional<Usage>> future : futures) {
        if (future.get(30, TimeUnit.SECONDS).isPresent()) {
          present++;
        }
      }
      assertThat(present).isEqualTo(10);
    }
    Integer dayUsed =
        jdbc.queryForObject(
            "SELECT day_used FROM search_provider_budgets WHERE provider = ?",
            Integer.class,
            provider);
    assertThat(dayUsed).isEqualTo(10);
  }

  @Test
  void 한도가_0이면_예약하지_않는다() {
    assertThat(repository.reserve(daily(0))).isEmpty();

    Integer rows =
        jdbc.queryForObject(
            "SELECT count(*) FROM search_provider_budgets WHERE provider = ?",
            Integer.class,
            provider);
    assertThat(rows).isZero();
  }

  @Test
  void 같은_키를_다시_저장하면_덮어쓴다() {
    Policy policy = daily(10);
    repository.save(policy, "key-1", "a");
    clock.advance(Duration.ofMinutes(1));
    repository.save(policy, "key-1", "b");

    assertThat(repository.find(policy, "key-1"))
        .hasValueSatisfying(cached -> {
          assertThat(cached.payload()).isEqualTo("b");
          assertThat(cached.fetchedAt()).isEqualTo(clock.instant());
        });
    assertThat(responseRows()).isEqualTo(1);
  }

  @Test
  void 유효기간이_지난_응답은_찾지_않고_저장할_때_지운다() {
    Policy policy =
        new Policy(
            provider,
            Duration.ofHours(1),
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE);
    Instant savedAt = clock.instant();
    repository.save(policy, "old", "[]");

    clock.set(savedAt.plus(Duration.ofMinutes(59)));
    assertThat(repository.find(policy, "old")).isPresent();

    clock.set(savedAt.plus(Duration.ofHours(1)));
    assertThat(repository.find(policy, "old")).isEmpty();
    assertThat(responseRows()).isEqualTo(1);

    clock.set(savedAt.plus(Duration.ofHours(2)));
    repository.save(policy, "new", "[]");
    assertThat(responseRows()).isEqualTo(1);
    assertThat(repository.find(policy, "new")).isPresent();
  }

  @Test
  void 새_호출이_없어도_주기_작업이_지난_응답을_지운다() {
    Policy policy =
        new Policy(
            provider,
            Duration.ofHours(1),
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE);
    // 미리 지우지 않는 공급사(Ignav, SerpApi)
    SearchProviderResponseCleaner cleaner =
        new SearchProviderResponseCleaner(
            repository, List.of(policy), Set.of(), Duration.ofMinutes(10));
    Instant savedAt = clock.instant();
    repository.save(policy, "old", "[]");
    clock.set(savedAt.plus(Duration.ofMinutes(50)));
    repository.save(policy, "fresh", "[]");

    // 조회는 지우지 않는다(요청 경로에서 삭제가 실패할 일이 없다)
    clock.set(savedAt.plus(Duration.ofMinutes(70)));
    assertThat(repository.find(policy, "old")).isEmpty();
    assertThat(responseRows()).isEqualTo(2);

    cleaner.purgeExpired();
    assertThat(responseRows()).isEqualTo(1);
    assertThat(repository.find(policy, "fresh")).isPresent();

    // 다시 돌아도(다른 인스턴스가 함께 돌아도) 결과가 같다
    cleaner.purgeExpired();
    assertThat(responseRows()).isEqualTo(1);
  }

  @Test
  void 미리_지우는_공급사는_주기_작업이_다음_실행_전에_만료될_행까지_지워_유효기간을_넘겨_남기지_않는다() {
    Policy policy =
        new Policy(
            provider,
            Duration.ofHours(1),
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE);
    Duration interval = Duration.ofMinutes(10);
    // 미리 지우는 공급사(Google Places)
    SearchProviderResponseCleaner cleaner =
        new SearchProviderResponseCleaner(repository, List.of(policy), Set.of(provider), interval);
    Instant start = clock.instant();
    for (int minute = 0; minute <= 60; minute += 5) {
      clock.set(start.plus(Duration.ofMinutes(minute)));
      repository.save(policy, "k" + minute, "[]");
    }

    // 50분에 저장한 행(1시간 50분에 만료)까지는 1시간 40분 실행이 지운다. 아직 유효한 행이 일찍 사라질 뿐 지난 응답을 돌려주지 않는다
    clock.set(start.plus(Duration.ofMinutes(100)));
    assertThat(repository.find(policy, "k50")).isPresent();
    cleaner.purgeExpired();
    assertThat(repository.find(policy, "k50")).isEmpty();
    assertThat(repository.find(policy, "k55")).isPresent();

    // 10분마다 제때 돌면 어느 시각에도 남은 행은 모두 유효기간 안이다(새 행은 7분마다 저장한다)
    for (int minute = 101; minute <= 240; minute++) {
      Instant at = start.plus(Duration.ofMinutes(minute));
      clock.set(at.minusSeconds(1));
      assertThat(oldestAge()).isLessThan(policy.cacheTtl());
      clock.set(at);
      if (minute % 10 == 0) {
        cleaner.purgeExpired();
      }
      if (minute % 7 == 0) {
        repository.save(policy, "r" + minute, "[]");
      }
    }
  }

  @Test
  void 미리_지우는_공급사는_정리_주기가_유효기간과_같으면_주기_작업이_저장한_행을_모두_지우고_유효기간을_넘겨_남기지_않는다() {
    Policy policy =
        new Policy(
            provider,
            Duration.ofHours(1),
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE);
    SearchProviderResponseCleaner cleaner =
        new SearchProviderResponseCleaner(
            repository, List.of(policy), Set.of(provider), Duration.ofHours(1));
    Instant start = clock.instant();
    repository.save(policy, "a", "[]");
    clock.advance(Duration.ofMinutes(1));
    repository.save(policy, "b", "[]");

    cleaner.purgeExpired();

    assertThat(responseRows()).isZero();

    // 1시간마다 제때 돌면 실행 직후 저장한 행도 다음 실행 전까지는 유효기간 안이다(새 행은 7분마다 저장한다)
    for (int minute = 2; minute <= 240; minute++) {
      Instant at = start.plus(Duration.ofMinutes(minute));
      clock.set(at.minusSeconds(1));
      assertThat(oldestAge()).isLessThan(policy.cacheTtl());
      clock.set(at);
      if (minute % 60 == 1) {
        cleaner.purgeExpired();
      }
      if (minute % 7 == 0 || minute % 60 == 1) {
        repository.save(policy, "r" + minute, "[]");
      }
    }
  }

  @Test
  void 미리_지우지_않는_공급사는_주기_작업이_유효한_행을_남기고_만료된_행만_지운다() {
    Policy policy =
        new Policy(
            provider,
            Duration.ofHours(1),
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE,
            Integer.MAX_VALUE);
    // 정리 주기가 유효기간보다 길어도 만들어진다
    SearchProviderResponseCleaner cleaner =
        new SearchProviderResponseCleaner(
            repository, List.of(policy), Set.of(), Duration.ofHours(2));
    Instant start = clock.instant();
    repository.save(policy, "a", "[]");
    clock.set(start.plus(Duration.ofMinutes(5)));
    repository.save(policy, "b", "[]");

    // 1분 남은 행도 지우지 않는다
    clock.set(start.plus(Duration.ofMinutes(59)));
    cleaner.purgeExpired();
    assertThat(responseRows()).isEqualTo(2);
    assertThat(repository.find(policy, "a")).isPresent();

    // 만료된 행만 지운다
    clock.set(start.plus(Duration.ofMinutes(60)));
    cleaner.purgeExpired();
    assertThat(responseRows()).isEqualTo(1);
    assertThat(repository.find(policy, "b")).isPresent();
  }

  /** 남은 행 중 가장 오래된 것의 나이. 없으면 0이다. */
  private Duration oldestAge() {
    Instant oldest =
        jdbc.queryForObject(
            "SELECT min(fetched_at) FROM search_provider_responses WHERE provider = ?",
            (rs, n) -> {
              OffsetDateTime value = rs.getObject(1, OffsetDateTime.class);
              return value == null ? null : value.toInstant();
            },
            provider);
    return oldest == null ? Duration.ZERO : Duration.between(oldest, clock.instant());
  }

  private Integer responseRows() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM search_provider_responses WHERE provider = ?",
        Integer.class,
        provider);
  }

  static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    void set(Instant instant) {
      now = instant;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
