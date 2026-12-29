package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.willReturn;

import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.service.SearchWatchService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 회차: 차례가 되면 한 대만 검색을 시작하고, 목표가를 넘으면 다음 회차를 기다린다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-interval=200ms",
      "trupass.auto-payment.enabled=true",
      "trupass.auto-payment.check-interval=1h",
      "trupass.auto-payment.price-watch.check-interval=1h",
      "trupass.auto-payment.result-mail-interval=1h",
      "trupass.auto-payment.mail-retry-interval=20ms",
      "trupass.documents.mail.send-interval=1h",
      "trupass.documents.app-url=https://trupass.test",
    })
@AutoConfigureMockMvc
@Testcontainers
class PriceWatchRoundFlowTest extends PriceWatchFlowSupport {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired PriceWatchStore watchStore;
  @MockitoSpyBean AutoPaymentPolicy policy;

  @Test
  void 차례가_되면_저장한_조건으로_검색을_시작한다() throws Exception {
    long watchId = registered();
    clock.advance(Duration.ofHours(12).minusSeconds(1));
    runner.runDue();
    assertThat(watch(watchId)).containsEntry("status", "WATCHING").containsEntry("round_count", 0);

    clock.advance(Duration.ofSeconds(1));
    runner.runDue();

    assertThat(watch(watchId)).containsEntry("status", "SEARCHING").containsEntry("round_count", 1);
    assertThat(
            jdbc.queryForMap(
                "SELECT origin, status, fixed_criteria::json ->> 'budget_krw' AS budget,"
                    + " fixed_criteria::json ->> 'departure_date' AS departure"
                    + " FROM search_versions WHERE search_id = ?",
                roundSearch(watchId)))
        .containsEntry("origin", "WATCH")
        .containsEntry("status", "IN_PROGRESS")
        .containsEntry("budget", "500000")
        .containsEntry("departure", "2026-12-18");
  }

  @Test
  void 서버_여러_대가_동시에_집어도_검색은_한_번만_시작한다() throws Exception {
    long watchId = registered();
    int before = searches();
    clock.advance(Duration.ofHours(12));
    CountDownLatch go = new CountDownLatch(1);
    List<Future<Boolean>> started = new ArrayList<>();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 8; i++) {
        started.add(
            pool.submit(() -> {
              go.await();
              return watchStore.advance(watchId);
            }));
      }
      go.countDown();
    }
    int winners = 0;
    for (Future<Boolean> one : started) {
      winners += one.get() ? 1 : 0;
    }
    assertThat(winners).isEqualTo(1);
    assertThat(searches()).isEqualTo(before + 1);
    assertThat(watch(watchId)).containsEntry("round_count", 1);
  }

  @Test
  void 동시에_5건까지만_검색하고_나머지는_자리가_나면_시작한다() throws Exception {
    List<Long> ids = new ArrayList<>();
    for (int i = 0; i < SearchWatchService.MAX_RUNNING + 1; i++) {
      setUp();
      ids.add(registered());
    }
    clock.advance(Duration.ofHours(12));
    runner.runDue();
    runner.runDue();
    long last = ids.getLast();
    assertThat(ids.subList(0, SearchWatchService.MAX_RUNNING))
        .allSatisfy(id -> assertThat(watchStatus(id)).isEqualTo("SEARCHING"));
    assertThat(watchStatus(last)).as("실패시키지 않고 미룬다").isEqualTo("WATCHING");

    watchFixtures.finish(roundSearch(ids.getFirst()), 380_000, 220_000);
    runner.runDue();
    assertThat(watchStatus(last)).isEqualTo("SEARCHING");
  }

  @Test
  void 서버_여러_대가_서로_다른_예약을_동시에_시작해도_5건을_넘지_않는다() throws Exception {
    List<Long> ids = new ArrayList<>();
    for (int i = 0; i < SearchWatchService.MAX_RUNNING + 3; i++) {
      setUp();
      ids.add(registered());
    }
    clock.advance(Duration.ofHours(12));
    CountDownLatch go = new CountDownLatch(1);
    List<Future<Boolean>> started = new ArrayList<>();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (Long id : ids) {
        started.add(
            pool.submit(() -> {
              go.await();
              return watchStore.advance(id);
            }));
      }
      go.countDown();
    }
    int winners = 0;
    for (Future<Boolean> one : started) {
      winners += one.get() ? 1 : 0;
    }
    assertThat(winners).isEqualTo(SearchWatchService.MAX_RUNNING);
    assertThat(ids.stream().filter(id -> watchStatus(id).equals("WATCHING"))).hasSize(3);
  }

  @Test
  void 예약을_멈춰도_아직_도는_검색은_자리를_차지한다() throws Exception {
    List<Long> ids = new ArrayList<>();
    long cancelledUser = 0;
    for (int i = 0; i < SearchWatchService.MAX_RUNNING + 1; i++) {
      setUp();
      ids.add(registered());
      if (i == 0) {
        cancelledUser = userId;
      }
    }
    clock.advance(Duration.ofHours(12));
    runner.runDue();
    watchStore.cancelByUser(cancelledUser, ids.getFirst());
    runner.runDue();
    assertThat(watchStatus(ids.getLast())).isEqualTo("WATCHING");
  }

  @Test
  void 자리가_차도_기한이_지났거나_결제할_수_없는_예약은_바로_끝낸다() throws Exception {
    List<Long> ids = new ArrayList<>();
    for (int i = 0; i < SearchWatchService.MAX_RUNNING + 2; i++) {
      setUp();
      ids.add(registered());
    }
    long unpayable = ids.getLast();
    long expired = ids.get(SearchWatchService.MAX_RUNNING);
    String nextCheck = "UPDATE price_watches SET next_check_at = next_check_at + ?::interval";
    jdbc.update(nextCheck + " WHERE id IN (?, ?)", "1 hour", unpayable, expired);
    clock.advance(Duration.ofHours(12));
    runner.runDue();
    assertThat(ids.subList(0, SearchWatchService.MAX_RUNNING))
        .allSatisfy(id -> assertThat(watchStatus(id)).isEqualTo("SEARCHING"));

    jdbc.update(nextCheck + " WHERE id IN (?, ?)", "-1 hour", unpayable, expired);
    jdbc.update("UPDATE price_watches SET deadline_at = next_check_at WHERE id = ?", expired);
    jdbc.update(
        "UPDATE mandates SET status = 'REVOKED', revoked_at = now() WHERE user_id = ?", userId);
    runner.runDue();
    assertThat(watchStatus(expired)).isEqualTo("EXPIRED");
    assertThat(watchStatus(unpayable)).isEqualTo("FAILED");
  }

  @Test
  void 자리를_기다리는_예약이_50건을_넘어도_뒤의_결제할_수_없는_예약을_확인한다() throws Exception {
    List<Long> ids = new ArrayList<>();
    for (int i = 0; i < SearchWatchService.MAX_RUNNING + 51; i++) {
      setUp();
      ids.add(registered());
    }
    long last = ids.getLast();
    jdbc.update(
        "UPDATE price_watches SET next_check_at = next_check_at + interval '1 second' WHERE id = ?",
        last);
    jdbc.update(
        "UPDATE mandates SET status = 'REVOKED', revoked_at = now() WHERE user_id = ?", userId);
    clock.advance(Duration.ofHours(12).plusSeconds(1));
    runner.runDue();
    assertThat(ids.stream().filter(id -> watchStatus(id).equals("SEARCHING")))
        .hasSize(SearchWatchService.MAX_RUNNING);
    assertThat(ids.stream().filter(id -> watchStatus(id).equals("WATCHING"))).hasSize(50);
    assertThat(watchStatus(last)).isEqualTo("FAILED");
  }

  @Test
  void 실행기가_거절한_회차는_다음_회차까지_기다리지_않고_곧_다시_한다() throws Exception {
    long watchId = registered();
    startRound(watchId);
    long rejected = roundSearch(watchId);
    jdbc.update(
        "UPDATE search_versions SET failure_code = ? WHERE search_id = ?",
        SearchErrorCode.SEARCH_BUSY.getCode(),
        rejected);
    fixtures.finishSearch(rejected, SearchStatus.FAILED);
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("WATCHING");

    clock.advance(PriceWatchPolicy.POSTPONE);
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("SEARCHING");
    assertThat(roundSearch(watchId)).isNotEqualTo(rejected);
  }

  @Test
  void 목표가를_넘으면_본_가격을_적고_다음_회차를_기다린다() throws Exception {
    long watchId = registered();
    round(watchId, 350_000, 210_000);
    assertThat(watch(watchId))
        .containsEntry("status", "WATCHING")
        .containsEntry("last_amount", 560_000L)
        .containsEntry("lowest_amount", 560_000L);
    round(watchId, 370_000, 210_000);
    assertThat(watch(watchId))
        .containsEntry("round_count", 2)
        .containsEntry("last_amount", 580_000L)
        .containsEntry("lowest_amount", 560_000L);
    assertThat(merchant.calls()).as("견적도 받지 않는다").isEmpty();
    assertThat(mails).as("회차마다 알리지 않는다").isEmpty();
    assertThat(notifications()).isEmpty();
  }

  @Test
  void 검색에_실패해도_다음_회차를_기다린다() throws Exception {
    long watchId = registered();
    startRound(watchId);
    fixtures.finishSearch(roundSearch(watchId), SearchStatus.FAILED);
    assertThat(watch(watchId))
        .containsEntry("status", "WATCHING")
        .containsEntry("last_amount", null)
        .containsEntry("last_checked_at", null);
    runner.runDue();
    assertThat(watchStatus(watchId)).as("바로 다시 검색하지 않는다").isEqualTo("WATCHING");
  }

  @Test
  void 끝나지_않는_회차는_포기하고_늦게_온_결과는_쓰지_않는다() throws Exception {
    long watchId = registered();
    startRound(watchId);
    clock.advance(PriceWatchPolicy.ROUND_LIMIT);
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("WATCHING");

    watchFixtures.finish(roundSearch(watchId), 200_000, 100_000);
    assertThat(watch(watchId))
        .containsEntry("status", "WATCHING")
        .containsEntry("last_amount", null);
  }

  @Test
  void 제한_시각에_온_결과는_포기하기_전이어도_쓰지_않는다() throws Exception {
    long watchId = registered();
    startRound(watchId);
    clock.advance(PriceWatchPolicy.ROUND_LIMIT);
    watchFixtures.finish(roundSearch(watchId), 200_000, 100_000);
    assertThat(watch(watchId))
        .containsEntry("status", "WATCHING")
        .containsEntry("last_amount", null);
    assertThat(autoPayments()).isZero();
  }

  @Test
  void 기한이_지나면_검색하지_않고_끝내고_알린다() throws Exception {
    long watchId = registered();
    int before = searches();
    // 12월 10일이 끝나는 시각(한국 시간)은 UTC로 10일 15시다.
    clock.set(java.time.Instant.parse("2026-12-10T15:00:00Z"));
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("EXPIRED");
    assertThat(searches()).isEqualTo(before);
    assertThat(notifications()).containsExactly("PRICE_WATCH_ENDED");
  }

  @Test
  void 기한_직전에_시작한_검색이_끝나지_않아도_기한이_되면_바로_끝낸다() throws Exception {
    long watchId = registered(",\"nightPaymentAgreed\":true");
    clock.set(java.time.Instant.parse("2026-12-10T14:59:00Z"));
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("SEARCHING");
    clock.advance(Duration.ofMinutes(1));
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("EXPIRED");
  }

  @Test
  void 결제할_수_없게_됐으면_검색하지_않고_까닭을_남기고_끝낸다() throws Exception {
    long revoked = registered();
    jdbc.update(
        "UPDATE mandates SET status = 'REVOKED', revoked_at = now() WHERE user_id = ?", userId);
    assertEndedBeforeSearch(revoked, "MANDATE_UNAVAILABLE");

    setUp();
    long conflict = registered();
    bookedTrips.trip(userId, "COMPLETED", null, "2026-12-20", 2);
    assertEndedBeforeSearch(conflict, "DATE_CONFLICT");

    setUp();
    long off = registered();
    willReturn(false).given(policy).openFor(anyLong());
    assertEndedBeforeSearch(off, "FEATURE_OFF");
  }

  private void assertEndedBeforeSearch(long watchId, String reason) {
    int before = searches();
    clock.advance(Duration.ofHours(12));
    runner.runDue();
    assertThat(watch(watchId)).containsEntry("status", "FAILED").containsEntry("reason", reason);
    assertThat(searches()).isEqualTo(before);
    assertThat(notifications()).containsExactly("PRICE_WATCH_ENDED");
  }

  @Test
  void 검색하는_중에_멈추면_결과가_와도_쓰지_않는다() throws Exception {
    long watchId = registered();
    startRound(watchId);
    watchStore.cancelByUser(userId, watchId);
    watchFixtures.finish(roundSearch(watchId), 200_000, 100_000);
    assertThat(watch(watchId))
        .containsEntry("status", "CANCELLED")
        .containsEntry("last_amount", null);
    assertThat(autoPayments()).isZero();
  }

  private void round(long watchId, long flightKrw, long stayKrw) {
    startRound(watchId);
    watchFixtures.finish(roundSearch(watchId), flightKrw, stayKrw);
  }
}
