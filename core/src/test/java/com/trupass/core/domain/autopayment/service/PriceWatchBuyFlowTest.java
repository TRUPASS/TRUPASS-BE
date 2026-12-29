package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.checkout.service.FakeMerchant.Fault;
import com.trupass.core.domain.checkout.service.FakeMerchant.Op;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 목표가에 닿은 뒤: 기존 자동 결제로 넘겨 한 번만 결제하고, 어떤 순서로 겹치거나 꺼져도 두 번 결제하지 않는다. */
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
class PriceWatchBuyFlowTest extends PriceWatchFlowSupport {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired TransactionTemplate transaction;
  @Autowired AutoPaymentPayer payer;
  @Autowired AutoPaymentStore paymentStore;
  @Autowired AutoPaymentResultMailer resultMailer;
  @Autowired PriceWatchService service;
  @MockitoSpyBean PaymentClient paymentClient;

  @BeforeEach
  void noMailsLeft() {
    jdbc.update(
        "UPDATE auto_payments SET result_mail_status = 'SENT' WHERE result_mail_status = 'PENDING'");
  }

  // ---------------------------------------------------------------- 결제

  @Test
  void 목표가에_닿으면_메일로_알리고_3분_뒤_한_번만_결제하고_끝낸다() throws Exception {
    long watchId = buying();
    assertThat(mails).as("조합 안내 메일").hasSize(1);
    clock.advance(Duration.ofSeconds(179));
    payer.payDue();
    assertThat(watchStatus(watchId)).isEqualTo("BUYING");

    clock.advance(Duration.ofSeconds(1));
    payer.payDue();
    awaitWatch(watchId, "COMPLETED");
    assertPaid(500_000L);

    int searches = searches();
    clock.advance(Duration.ofHours(12));
    runner.runDue();
    payer.payDue();
    assertThat(searches()).as("끝난 뒤에는 다시 검색하지 않는다").isEqualTo(searches);
    assertPaid(500_000L);
  }

  @Test
  void 여러_서버가_동시에_결제하려_해도_한_번만_결제한다() throws Exception {
    long watchId = buying();
    clock.advance(Duration.ofMinutes(3));
    var due = paymentStore.due();
    assertThat(due).hasSize(1);
    together(8, i -> payer.pay(due.getFirst()));
    awaitWatch(watchId, "COMPLETED");
    assertPaid(500_000L);
  }

  @Test
  void 승인을_적은_직후_서버가_꺼져도_이어서_한_번만_결제한다() throws Exception {
    long watchId = buying();
    clock.advance(Duration.ofMinutes(3));
    jdbc.update(
        """
        WITH approved AS (
          UPDATE checkouts SET status = 'IN_PROGRESS', auto_approved = true, approved_at = ?::timestamptz
          WHERE user_id = ? RETURNING id)
        UPDATE auto_payments SET status = 'PAYING', charge = 'PENDING'
        WHERE checkout_id IN (SELECT id FROM approved)
        """,
        clock.instant().toString(),
        userId);
    payer.payDue();
    awaitWatch(watchId, "COMPLETED");
    assertPaid(500_000L);
  }

  // ---------------------------------------------------------------- 다음 회차

  @Test
  void 확정_금액이_목표가를_넘으면_알리지_않고_다음_회차에_다시_시도해_한_번만_결제한다() throws Exception {
    long watchId = registered();
    merchant.quotePrice("A", 300_001);
    startRound(watchId);
    watchFixtures.finish(roundSearch(watchId), 300_000, 200_000);
    awaitWatch(watchId, "WATCHING");
    assertThat(
            jdbc.queryForMap(
                "SELECT status, reason FROM auto_payments WHERE price_watch_id = ?", watchId))
        .containsEntry("status", "SKIPPED")
        .containsEntry("reason", "OVER_TARGET");
    resultMailer.sendDue();
    assertThat(mails).isEmpty();
    assertThat(notifications()).isEmpty();
    verify(paymentClient, never()).approveWithBillingKey(any());

    merchant.quotePrice("A", 300_000);
    startRound(watchId);
    watchFixtures.finish(roundSearch(watchId), 300_000, 200_000);
    awaitStatus(roundSearch(watchId), "SCHEDULED");
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitWatch(watchId, "COMPLETED");
    assertThat(watch(watchId)).containsEntry("round_count", 2);
    assertPaid(500_000L);
  }

  @Test
  void 결제_직전에_월_한도를_넘으면_알리지_않고_다음_회차를_기다린다() throws Exception {
    long watchId = buying();
    jdbc.update("UPDATE mandates SET monthly_limit = 100000 WHERE user_id = ?", userId);
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    assertThat(watchStatus(watchId)).isEqualTo("WATCHING");
    assertThat(
            jdbc.queryForMap(
                "SELECT status, reason FROM auto_payments WHERE price_watch_id = ?", watchId))
        .containsEntry("status", "SKIPPED")
        .containsEntry("reason", "OVER_MONTHLY_LIMIT");
    resultMailer.sendDue();
    assertThat(mails).as("조합 안내 메일뿐이다").hasSize(1);
    assertThat(notifications()).isEmpty();
    verify(paymentClient, never()).approveWithBillingKey(any());
  }

  @Test
  void 날짜가_다른_항공편은_목표가보다_싸도_결제하지_않는다() throws Exception {
    long watchId = registered();
    startRound(watchId);
    watchFixtures.finish(roundSearch(watchId), 100_000, 100_000, 1);
    assertThat(watchStatus(watchId)).isEqualTo("WATCHING");
    assertThat(autoPayments()).isZero();
  }

  @Test
  void 직접_켠_자동_결제가_있으면_검색을_미루고_결제도_넘기지_않는다() throws Exception {
    long watchId = registered();
    start(travelers(2)).andExpect(status().isOk());
    int searches = searches();
    clock.advance(Duration.ofHours(12));
    runner.runDue();
    assertThat(searches()).isEqualTo(searches);
    assertThat(watchStatus(watchId)).isEqualTo("WATCHING");
    runner.runDue();
    assertThat(watchStatus(watchId)).as("차례에서 빠져 뒤의 예약을 막지 않는다").isEqualTo("WATCHING");
    assertThat(((java.sql.Timestamp) watch(watchId).get("next_check_at")).toInstant())
        .isEqualTo(clock.instant().plus(PriceWatchPolicy.POSTPONE));
    jdbc.update(
        "UPDATE auto_payments SET status = 'CANCELLED', finished_at = now() WHERE user_id = ?",
        userId);
    clock.advance(PriceWatchPolicy.POSTPONE);
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("SEARCHING");

    // 검색하는 사이에 켠 것이어도 하나만 결제한다.
    setUp();
    long searching = registered();
    startRound(searching);
    clock.set(Instant.parse("2026-12-01T00:00:00Z"));
    start(travelers(2)).andExpect(status().isOk());
    clock.advance(Duration.ofHours(12));
    watchFixtures.finish(roundSearch(searching), 300_000, 200_000);
    assertThat(watchStatus(searching)).isEqualTo("WATCHING");
    assertThat(autoPayments()).isEqualTo(1);
  }

  @Test
  void 결제로_넘기는_순간_직접_켠_자동_결제와_겹쳐도_검색_결과와_가격은_남는다() throws Exception {
    long watchId = registered();
    startRound(watchId);
    long searchId = roundSearch(watchId);
    long direct = watchFixtures.source(userId, 380_000, 220_000);
    CountDownLatch inserted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<Boolean> user =
          pool.submit(() ->
              transaction.execute(tx -> {
                insertDirect(direct);
                inserted.countDown();
                try {
                  return commit.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                  throw new IllegalStateException(e);
                }
              }));
      assertThat(inserted.await(20, TimeUnit.SECONDS)).isTrue();
      Future<?> round = pool.submit(() -> watchFixtures.finish(searchId, 300_000, 200_000));
      awaitBlockedInsert();
      commit.countDown();
      user.get(20, TimeUnit.SECONDS);
      round.get(20, TimeUnit.SECONDS);
    }
    assertThat(autoPayments()).isEqualTo(1);
    assertThat(watch(watchId))
        .containsEntry("status", "WATCHING")
        .containsEntry("last_amount", 500_000L);
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM search_versions WHERE search_id = ?", String.class, searchId))
        .isEqualTo("COMPLETED");
  }

  private void insertDirect(long searchId) {
    jdbc.update(
        """
        INSERT INTO auto_payments (user_id, search_id, search_version_no, status, charge,
            traveler_ids, personal_info_agreed_at, created_at, updated_at)
        VALUES (?, ?, 1, 'PREPARING', 'NONE', '{}', now(), now(), now())
        """,
        userId,
        searchId);
  }

  /** 넘기는 쪽의 INSERT가 커밋하지 않은 자동 결제를 기다릴 때까지. pg_stat_activity는 트랜잭션 안에서 갱신되지 않아 밖에서 부른다. */
  private void awaitBlockedInsert() {
    for (int i = 0; i < 200; i++) {
      if (jdbc.queryForObject(
              "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'"
                  + " AND query ILIKE '%INSERT INTO auto_payments%'",
              Integer.class)
          > 0) {
        return;
      }
      LockSupport.parkNanos(50_000_000);
    }
    throw new AssertionError("insert did not wait");
  }

  @Test
  void 검색하는_사이_기한이_지났으면_결제하지_않는다() throws Exception {
    long watchId = registered(",\"nightPaymentAgreed\":true");
    clock.set(Instant.parse("2026-12-10T14:59:00Z"));
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("SEARCHING");
    clock.advance(Duration.ofMinutes(1));
    watchFixtures.finish(roundSearch(watchId), 300_000, 200_000);
    runner.runDue();
    assertThat(watchStatus(watchId)).isEqualTo("EXPIRED");
    assertThat(autoPayments()).isZero();
  }

  // ---------------------------------------------------------------- 실패

  @Test
  void 카드가_거절되면_끝내고_다시_결제하지_않는다() throws Exception {
    autoMandate();
    long source = watchFixtures.source(userId, 800_000, 300_000);
    register(source, 1_000_000, "2026-12-10", travelers(2)).andExpect(status().isOk());
    long watchId =
        jdbc.queryForObject("SELECT id FROM price_watches WHERE user_id = ?", Long.class, userId);
    // Mock PG는 999,999원을 거절한다.
    merchant.quotePrice("A", 799_999);
    startRound(watchId);
    watchFixtures.finish(roundSearch(watchId), 790_000, 200_000);
    awaitStatus(roundSearch(watchId), "SCHEDULED");
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitWatch(watchId, "FAILED");
    assertThat(watch(watchId)).containsEntry("reason", "CARD_DECLINED");

    clock.advance(Duration.ofHours(12));
    runner.runDue();
    payer.payDue();
    verify(paymentClient, times(1)).approveWithBillingKey(any());
    assertThat(ledger("CUSTOMER_PAYMENT")).isEmpty();
  }

  @Test
  void 예약하지_못하면_모두_환불하고_끝낸다() throws Exception {
    long watchId = buying();
    merchant.fail(Op.CONFIRM, "B", Fault.BEFORE, MerchantErrorCode.TIMEOUT, 2);
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitWatch(watchId, "FAILED");
    assertThat(watch(watchId)).containsEntry("reason", "BOOKING_FAILED");
    assertThat(ledger("CUSTOMER_PAYMENT")).containsExactly(500_000L);
    assertThat(ledger("CUSTOMER_REFUND").stream().mapToLong(Math::abs).sum()).isEqualTo(500_000L);

    clock.advance(Duration.ofHours(12));
    runner.runDue();
    verify(paymentClient, times(1)).approveWithBillingKey(any());
  }

  @Test
  void 한_예약으로_결제를_두_번_시도하는_것은_DB도_막는다() throws Exception {
    long watchId = buying();
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitWatch(watchId, "COMPLETED");
    long other = watchFixtures.source(userId, 300_000, 200_000);
    assertThatThrownBy(() ->
            jdbc.update(
                "UPDATE auto_payments SET price_watch_id = ? WHERE id = ?", watchId, copy(other)))
        .isInstanceOf(DuplicateKeyException.class)
        .hasMessageContaining("uk_auto_payments_price_watch");
  }

  /** 같은 회원의 끝난 자동 결제를 하나 더 만든다. */
  private long copy(long searchId) {
    return jdbc.queryForObject(
        """
        INSERT INTO auto_payments (user_id, search_id, search_version_no, status, reason, charge,
            traveler_ids, personal_info_agreed_at, created_at, updated_at, finished_at)
        SELECT user_id, ?, 1, 'FAILED', 'CARD_DECLINED', 'NONE', traveler_ids,
            personal_info_agreed_at, now(), now(), now()
        FROM auto_payments WHERE user_id = ? RETURNING id
        """,
        Long.class,
        searchId,
        userId);
  }

  // ---------------------------------------------------------------- 멈추기

  @Test
  void 삼분을_세는_중에_멈추면_자동_결제도_함께_멈춘다() throws Exception {
    long watchId = buying();
    service.cancel(userId, watchId);
    assertThat(watch(watchId)).containsEntry("status", "CANCELLED").containsEntry("reason", "USER");
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    verify(paymentClient, never()).approveWithBillingKey(any());

    setUp();
    long byMail = buying();
    cancelByToken(cancelToken(mails.getLast())).andExpect(status().isOk());
    assertThat(watch(byMail))
        .containsEntry("status", "CANCELLED")
        .containsEntry("reason", "MAIL_LINK");
  }

  @Test
  void 결제를_시작한_뒤에는_멈출_수_없다() throws Exception {
    long watchId = buying();
    CountDownLatch paying = new CountDownLatch(1);
    CountDownLatch go = new CountDownLatch(1);
    merchant.beforeNext(
        Op.PAY,
        "B",
        () -> {
          paying.countDown();
          try {
            go.await();
          } catch (InterruptedException e) {
            throw new IllegalStateException(e);
          }
        });
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    paying.await();
    try {
      assertThatThrownBy(() -> service.cancel(userId, watchId))
          .isInstanceOfSatisfying(
              GeneralException.class,
              e -> assertThat(e.getErrorCode()).isEqualTo(AutoPaymentErrorCode.ALREADY_PAYING));
    } finally {
      go.countDown();
    }
    awaitWatch(watchId, "COMPLETED");
    assertPaid(500_000L);
  }

  @Test
  void 멈추기와_결제가_겹치면_둘_중_하나만_된다() throws Exception {
    for (int round = 0; round < 5; round++) {
      setUp();
      long watchId = buying();
      clock.advance(Duration.ofMinutes(3));
      together(
          2,
          i -> {
            if (i == 0) {
              payer.payDue();
            } else {
              cancelUnlessPaying(watchId);
            }
          });
      if (watchStatus(watchId).equals("CANCELLED")) {
        assertThat(ledger("CUSTOMER_PAYMENT")).isEmpty();
      } else {
        awaitWatch(watchId, "COMPLETED");
        assertPaid(500_000L);
      }
    }
  }

  @Test
  void 이미_넘긴_회차의_검색이_끝났다고_다시_와도_멈추기와_교착되지_않는다() throws Exception {
    for (int round = 0; round < 5; round++) {
      setUp();
      long watchId = buying();
      long searchId = roundSearch(watchId);
      together(
          2,
          i -> {
            if (i == 0) {
              fixtures.finishSearch(searchId, SearchStatus.FAILED);
            } else {
              service.cancel(userId, watchId);
            }
          });
      assertThat(watchStatus(watchId)).isEqualTo("CANCELLED");
    }
  }

  @Test
  void 멈추기와_목표가_도달이_겹쳐도_멈춘_뒤에는_결제하지_않는다() throws Exception {
    for (int round = 0; round < 5; round++) {
      setUp();
      long watchId = registered();
      startRound(watchId);
      long searchId = roundSearch(watchId);
      together(
          2,
          i -> {
            if (i == 0) {
              watchFixtures.finish(searchId, 300_000, 200_000);
            } else {
              service.cancel(userId, watchId);
            }
          });
      assertThat(watchStatus(watchId)).isEqualTo("CANCELLED");
      clock.advance(Duration.ofMinutes(3));
      payer.payDue();
      assertThat(ledger("CUSTOMER_PAYMENT")).isEmpty();
      assertThat(
              jdbc.queryForObject(
                  "SELECT count(*) FROM auto_payments WHERE price_watch_id = ? AND status <> 'CANCELLED'",
                  Integer.class,
                  watchId))
          .isZero();
    }
  }

  // ---------------------------------------------------------------- 도우미

  @FunctionalInterface
  private interface Task {
    void run(int index) throws Exception;
  }

  /** 여러 스레드가 한꺼번에 시작하게 한다. */
  private static void together(int count, Task task) throws Exception {
    CountDownLatch go = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<?>> running = new ArrayList<>();
      for (int i = 0; i < count; i++) {
        int index = i;
        running.add(
            pool.submit(() -> {
              go.await();
              task.run(index);
              return null;
            }));
      }
      go.countDown();
      for (Future<?> one : running) {
        one.get();
      }
    }
  }

  private void cancelUnlessPaying(long watchId) {
    try {
      service.cancel(userId, watchId);
    } catch (GeneralException e) {
      assertThat(e.getErrorCode()).isEqualTo(AutoPaymentErrorCode.ALREADY_PAYING);
    }
  }

  /** 첫 회차에 목표가에 닿아 메일을 보내고 3분을 세는 예약. 확정 금액은 목표가와 같은 50만 원이다. */
  private long buying() throws Exception {
    long watchId = registered();
    startRound(watchId);
    watchFixtures.finish(roundSearch(watchId), 300_000, 200_000);
    awaitStatus(roundSearch(watchId), "SCHEDULED");
    assertThat(watchStatus(watchId)).isEqualTo("BUYING");
    return watchId;
  }

  private void assertPaid(long amount) {
    assertThat(ledger("CUSTOMER_PAYMENT")).containsExactly(amount);
  }

  private List<Long> ledger(String type) {
    return jdbc.queryForList(
        "SELECT l.amount FROM ledger_entries l JOIN checkouts c ON c.id = l.checkout_id"
            + " WHERE c.user_id = ? AND l.entry_type = ?",
        Long.class,
        userId,
        type);
  }
}
