package com.trupass.core.domain.reconciliation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 결제사 기록과 원장을 맞춰 보는 작업. 주문 · 원장은 DB에 넣고, 결제사는 날마다의 거래와 결제별 합계를 정해 준다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-enabled=false",
      "trupass.payment.reconcile-initial-delay=1d"
    })
@Testcontainers
@Import(ClockOverride.class)
class PaymentReconcilerFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final LocalDate YESTERDAY = LocalDate.of(2026, 11, 30);
  private static final Instant NOON = YESTERDAY.atTime(12, 0).atZone(SEOUL).toInstant();

  @Autowired PaymentReconciler reconciler;
  @Autowired JdbcTemplate jdbc;
  @Autowired MutableClock clock;

  @MockitoBean PaymentClient pg;

  private final Map<LocalDate, List<PaymentClientResDTO.Transaction>> transactions =
      new HashMap<>();
  private final Map<String, PaymentClientResDTO.PaymentTotals> totals = new HashMap<>();
  private long userId;
  private long cardId;

  private record Paid(long checkoutId, String orderNo, String paymentId) {}

  @BeforeEach
  void setUp() {
    clock.set(ClockOverride.T0); // 2026-12-01 09:00 한국 시간
    jdbc.update("DELETE FROM payment_differences");
    jdbc.update("DELETE FROM payment_reconciliations");
    jdbc.update("DELETE FROM ledger_entries");
    userId =
        jdbc.queryForObject(
            "INSERT INTO users (email, google_sub, name, created_at, updated_at, last_login_at)"
                + " VALUES (?, ?, '대사', now(), now(), now()) RETURNING id",
            Long.class,
            UUID.randomUUID() + "@example.com",
            UUID.randomUUID().toString());
    cardId =
        jdbc.queryForObject(
            "INSERT INTO payment_methods (user_id, billing_key, card_company, card_type,"
                + " card_last4, status, created_at, updated_at)"
                + " VALUES (?, 'x', '신한', 'CREDIT', '1234', 'ACTIVE', now(), now()) RETURNING id",
            Long.class,
            userId);
    given(pg.provider()).willReturn("toss");
    given(pg.supportsRecords()).willReturn(true);
    given(pg.transactions(any(), any()))
        .willAnswer(call ->
            transactions.getOrDefault(LocalDate.ofInstant(call.getArgument(0), SEOUL), List.of()));
    given(pg.totals(anyString()))
        .willAnswer(call -> {
          PaymentClientResDTO.PaymentTotals found = totals.get(call.<String>getArgument(0));
          if (found == null) {
            throw new GeneralException(PaymentErrorCode.PAYMENT_NOT_FOUND);
          }
          return found;
        });
  }

  @Test
  void 양쪽이_같으면_날마다_한_번만_보고_차이를_적지_않는다() {
    Paid paid = order("toss");
    pay(paid, 500_000, NOON);
    atPg(paid, paid.paymentId(), 500_000, 0, YESTERDAY);

    reconciler.run();
    reconciler.run();

    assertThat(day(YESTERDAY))
        .containsEntry("checked_orders", 1)
        .containsEntry("unknown_payments", 0)
        .containsEntry("differences", 0);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_reconciliations", Integer.class))
        .as("지난 7일을 본다")
        .isEqualTo(7);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_differences", Integer.class))
        .isZero();
    verify(pg, times(7)).transactions(any(), any());
    verify(pg)
        .transactions(Instant.parse("2026-11-29T15:00:00Z"), Instant.parse("2026-11-30T15:00:00Z"));
  }

  @Test
  void 하루가_끝나고_세_시간이_지나야_그_날을_본다() {
    clock.set(Instant.parse("2026-11-30T17:59:59Z")); // 12-01 02:59:59
    reconciler.run();
    assertThat(checked(YESTERDAY)).isFalse();
    assertThat(checked(YESTERDAY.minusDays(1))).isTrue();

    clock.advance(Duration.ofSeconds(1));
    reconciler.run();
    assertThat(checked(YESTERDAY)).isTrue();
  }

  @Test
  void 응답을_잃어_원장에_없는_결제를_찾고_원장에_적히면_풀린_것으로_적는다() {
    Paid paid = order("toss");
    atPg(paid, "pay_lost", 500_000, 0, YESTERDAY);

    reconciler.run();
    assertThat(difference(paid))
        .containsEntry("pg_paid", 500_000L)
        .containsEntry("ledger_paid", 0L)
        .containsEntry("resolved_at", null);
    assertThat(paymentIds(paid)).containsExactly("pay_lost");
    assertThat(day(YESTERDAY)).containsEntry("differences", 1);

    clock.advance(Duration.ofHours(1));
    reconciler.run();
    assertThat(difference(paid)).as("아직 풀리지 않았다").containsEntry("resolved_at", null);

    ledger(paid, "CUSTOMER_PAYMENT", "COLLECT", 500_000, "pay_lost", clock.instant());
    clock.advance(Duration.ofHours(1));
    reconciler.run();
    assertThat(difference(paid))
        .containsEntry("ledger_paid", 500_000L)
        .containsEntry("resolved_at", Timestamp.from(clock.instant()));
  }

  @Test
  void 한_주문이_두_번_결제됐으면_찾는다() {
    Paid paid = order("toss");
    pay(paid, 500_000, NOON);
    atPg(paid, paid.paymentId(), 500_000, 0, YESTERDAY);
    atPg(paid, "pay_double", 500_000, 0, YESTERDAY);

    reconciler.run();

    assertThat(difference(paid))
        .containsEntry("pg_paid", 1_000_000L)
        .containsEntry("ledger_paid", 500_000L);
    assertThat(paymentIds(paid)).containsExactlyInAnyOrder(paid.paymentId(), "pay_double");
  }

  @Test
  void 결제사에서만_취소된_돈과_결제사에_없는_결제를_찾는다() {
    Paid cancelled = order("toss");
    pay(cancelled, 500_000, NOON.minus(Duration.ofDays(3)));
    atPg(cancelled, cancelled.paymentId(), 500_000, 200_000, YESTERDAY);
    Paid missing = order("toss");
    pay(missing, 300_000, NOON);

    reconciler.run();

    assertThat(difference(cancelled))
        .containsEntry("pg_refunded", 200_000L)
        .containsEntry("ledger_refunded", 0L);
    assertThat(difference(missing))
        .containsEntry("pg_paid", 0L)
        .containsEntry("ledger_paid", 300_000L);
  }

  @Test
  void 자정을_넘겨_적었거나_여러_번_나눠_취소한_환불은_차이가_아니다() {
    Paid paid = order("toss");
    pay(paid, 500_000, NOON);
    atPg(paid, paid.paymentId(), 500_000, 500_000, YESTERDAY);
    ledger(paid, "CUSTOMER_REFUND", "R1", 200_000, paid.paymentId(), NOON);
    ledger(
        paid, "CUSTOMER_REFUND", "R2", 300_000, paid.paymentId(), NOON.plus(Duration.ofHours(13)));

    reconciler.run();

    assertThat(day(YESTERDAY)).containsEntry("checked_orders", 1).containsEntry("differences", 0);
  }

  @Test
  void 우리_주문이_아닌_결제는_세기만_하고_다른_결제사의_주문은_보지_않는다() {
    Paid mock = order("mock");
    pay(mock, 500_000, NOON);
    transactions
        .computeIfAbsent(YESTERDAY, d -> new ArrayList<>())
        .add(new PaymentClientResDTO.Transaction("pay_other", "someone-else"));

    reconciler.run();

    assertThat(day(YESTERDAY))
        .containsEntry("checked_orders", 0)
        .containsEntry("unknown_payments", 1)
        .containsEntry("differences", 0);
    verify(pg, never()).totals(anyString());
  }

  @Test
  void 결제사_조회가_실패하면_그_날을_적지_않고_다음에_다시_본다() {
    Paid paid = order("toss");
    pay(paid, 500_000, NOON);
    atPg(paid, paid.paymentId(), 500_000, 0, YESTERDAY);
    given(pg.totals(paid.paymentId())).willThrow(new GeneralException(PaymentErrorCode.PG_TIMEOUT));

    reconciler.run();
    assertThat(checked(YESTERDAY)).isFalse();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_differences", Integer.class))
        .isZero();

    doReturn(totals.get(paid.paymentId())).when(pg).totals(paid.paymentId());
    reconciler.run();
    assertThat(day(YESTERDAY)).containsEntry("checked_orders", 1).containsEntry("differences", 0);
  }

  @Test
  void 풀린_뒤에_다시_어긋나면_다시_연다() {
    Paid paid = order("toss");
    pay(paid, 500_000, NOON);
    atPg(paid, paid.paymentId(), 500_000, 100_000, YESTERDAY);
    reconciler.run();
    ledger(paid, "CUSTOMER_REFUND", "R1", 100_000, paid.paymentId(), clock.instant());
    reconciler.run();
    assertThat(difference(paid).get("resolved_at")).isNotNull();

    atPg(paid, paid.paymentId(), 500_000, 150_000, YESTERDAY.plusDays(1));
    clock.advance(Duration.ofDays(1));
    reconciler.run();

    assertThat(difference(paid))
        .containsEntry("pg_refunded", 150_000L)
        .containsEntry("ledger_refunded", 100_000L)
        .containsEntry("day", Date.valueOf(YESTERDAY.plusDays(1)))
        .containsEntry("resolved_at", null);
  }

  @Test
  void 지난_결제를_조회할_수_없는_결제사면_아무것도_하지_않는다() {
    given(pg.supportsRecords()).willReturn(false);
    Paid paid = order("toss");
    pay(paid, 500_000, NOON);

    reconciler.run();

    verify(pg, never()).transactions(any(), any());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_reconciliations", Integer.class))
        .isZero();
  }

  private Paid order(String provider) {
    String orderNo = "co_" + UUID.randomUUID();
    Long id =
        jdbc.queryForObject(
            "INSERT INTO checkouts (public_id, user_id, payment_method_id, payment_provider,"
                + " order_name, total_amount, currency, status, created_at, updated_at)"
                + " VALUES (?, ?, ?, ?, '도쿄', 500000, 'KRW', 'COMPLETED', now(), now()) RETURNING id",
            Long.class,
            orderNo,
            userId,
            cardId,
            provider);
    return new Paid(id, orderNo, "pay_" + UUID.randomUUID());
  }

  private void pay(Paid paid, long amount, Instant at) {
    ledger(paid, "CUSTOMER_PAYMENT", "COLLECT", amount, paid.paymentId(), at);
  }

  private void ledger(
      Paid paid, String type, String step, long amount, String paymentId, Instant at) {
    boolean payment = type.equals("CUSTOMER_PAYMENT");
    jdbc.update(
        "INSERT INTO ledger_entries (entry_key, checkout_id, entry_type, debit_account,"
            + " credit_account, merchant_id, amount, currency, external_id, occurred_at)"
            + " VALUES (?, ?, ?, ?, ?, 'trupass', ?, 'KRW', ?, ?)",
        paid.orderNo() + ":trupass:" + step,
        paid.checkoutId(),
        type,
        payment ? "PG_RECEIVABLE" : "CUSTOMER_DEPOSIT",
        payment ? "CUSTOMER_DEPOSIT" : "PG_RECEIVABLE",
        amount,
        paymentId,
        Timestamp.from(at));
  }

  /** 결제사에 그 날 거래가 있었고, 결제의 지금까지 합계는 이렇다. */
  private void atPg(Paid paid, String paymentId, long amount, long cancelled, LocalDate day) {
    transactions
        .computeIfAbsent(day, d -> new ArrayList<>())
        .add(new PaymentClientResDTO.Transaction(paymentId, paid.orderNo()));
    totals.put(
        paymentId,
        new PaymentClientResDTO.PaymentTotals(
            paymentId, paid.orderNo(), Money.krw(amount), Money.krw(cancelled)));
  }

  private Map<String, Object> day(LocalDate day) {
    return jdbc.queryForMap("SELECT * FROM payment_reconciliations WHERE day = ?", day);
  }

  private boolean checked(LocalDate day) {
    return jdbc.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM payment_reconciliations WHERE day = ?)", Boolean.class, day);
  }

  private Map<String, Object> difference(Paid paid) {
    return jdbc.queryForMap(
        "SELECT * FROM payment_differences WHERE checkout_id = ?", paid.checkoutId());
  }

  private List<String> paymentIds(Paid paid) {
    return jdbc.queryForList(
        "SELECT unnest(payment_ids) FROM payment_differences WHERE checkout_id = ?",
        String.class,
        paid.checkoutId());
  }
}
