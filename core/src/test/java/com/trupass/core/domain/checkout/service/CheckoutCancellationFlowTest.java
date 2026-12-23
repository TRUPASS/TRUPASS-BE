package com.trupass.core.domain.checkout.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.repository.CheckoutTripRepository;
import com.trupass.core.domain.checkout.service.CheckoutService.StartCommand;
import com.trupass.core.domain.checkout.service.CheckoutService.StartItem;
import com.trupass.core.domain.checkout.service.FakeMerchant.Fault;
import com.trupass.core.domain.checkout.service.FakeMerchant.Op;
import com.trupass.core.domain.ledger.service.LedgerService;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.event.PaymentStatusChangedEvent;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 완료된 예약의 취소: 실제 DB와 Mock PG, 판매자는 {@link FakeMerchant}. 환불 금액과 원장, 판매자 거절, 일부만 취소됐을 때, 상대가 답하지 않을
 * 때 이어 가기를 본다. 취소는 {@code runner.run}으로 한 차례씩 직접 이어 간다.
 */
@SpringBootTest(properties = "trupass.checkout.resume-enabled=false")
@Testcontainers
@Import({ClockOverride.class, CheckoutCancellationFlowTest.FakeMerchantConfig.class})
class CheckoutCancellationFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @TestConfiguration(proxyBeanMethods = false)
  static class FakeMerchantConfig {
    @Bean
    @Primary
    FakeMerchant fakeMerchant() {
      return new FakeMerchant();
    }
  }

  private static final StartItem FLIGHT =
      new StartItem("A", "A-1", OfferCategory.FLIGHT, "인천→나리타", 1, 100_000);
  private static final StartItem STAY =
      new StartItem("B", "B-1", OfferCategory.STAY, "도쿄 호텔 2박", 1, 50_000);

  @Autowired CheckoutService checkoutService;
  @Autowired CheckoutCancellationService cancellationService;
  @Autowired CheckoutStore store;
  @Autowired CheckoutRunner runner;
  @Autowired CheckoutTripRepository tripRepository;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired LedgerService ledgerService;
  @Autowired FakeMerchant merchant;
  @Autowired MutableClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired ApplicationEventPublisher publisher;

  @MockitoSpyBean PaymentClient paymentClient;

  private long userId;
  private long checkoutId;

  @BeforeEach
  void setUp() {
    clock.set(ClockOverride.T0);
    merchant.reset();
    merchant.offer("A-1", 100_000);
    merchant.offer("B-1", 50_000);
    userId = newUser();
    checkoutId = booked();
  }

  // ---------------------------------------------------------------- 끝까지

  @Test
  void 판매자가_전액을_돌려주면_결제를_전부_취소하고_원장이_0으로_끝난다() {
    Checkout done = cancel(150_000);

    assertThat(done.getStatus()).isEqualTo(CheckoutStatus.CANCELLED);
    assertThat(done.getRefundedAmount()).isEqualTo(150_000);
    assertThat(done.getCancelledAt()).isEqualTo(ClockOverride.T0);
    assertThat(done.getFinishedAt()).as("예약이 끝난 시각은 그대로다").isEqualTo(ClockOverride.T0);
    assertThat(done.getLeaseOwner()).isNull();
    assertThat(cancelCalls()).as("항공부터 취소한다").containsExactly("CANCEL A", "CANCEL B");
    assertThat(capturedRefund().cancelAmount()).as("전체 취소").isNull();
    assertThat(ledger())
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 150_000),
            entry("MERCHANT_PAYMENT", "A", 100_000),
            entry("MERCHANT_PAYMENT", "B", 50_000),
            entry("MERCHANT_REFUND", "A", 100_000),
            entry("MERCHANT_REFUND", "B", 50_000),
            entry("CUSTOMER_REFUND", "trupass", 150_000));
    assertThat(ledgerService.customerDeposit(checkoutId)).isZero();
    assertThat(cancelledMails()).isEqualTo(1);
  }

  @Test
  void 판매자가_수수료를_떼면_돌려받은_만큼만_환불한다() {
    merchant.refundFee("A", 30_000);

    Checkout done = cancel(120_000);

    assertThat(done.getStatus()).isEqualTo(CheckoutStatus.CANCELLED);
    assertThat(done.getRefundedAmount()).isEqualTo(120_000);
    assertThat(capturedRefund().cancelAmount()).isEqualTo(Money.krw(120_000));
    assertThat(ledgerService.customerDeposit(checkoutId)).isZero();
  }

  @Test
  void 돌려받을_돈이_없는_예약도_취소하고_결제사는_부르지_않는다() {
    merchant.refundFee("A", 100_000);
    merchant.refundFee("B", 50_000);

    Checkout done = cancel(0);

    assertThat(done.getStatus()).isEqualTo(CheckoutStatus.CANCELLED);
    assertThat(done.getRefundedAmount()).isZero();
    verify(paymentClient, never()).cancel(any());
  }

  // ---------------------------------------------------------------- 거절 · 일부만

  @Test
  void 항공이_취소를_거절하면_숙소는_건드리지_않고_예약을_그대로_둔다() {
    merchant.fail(Op.CANCEL, "A", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);

    Checkout kept = cancel(150_000);

    assertThat(kept.getStatus()).isEqualTo(CheckoutStatus.COMPLETED);
    assertThat(kept.getCancelError()).isEqualTo(MerchantErrorCode.REJECTED.getCode());
    assertThat(kept.getLeaseOwner()).isNull();
    assertThat(cancelCalls()).containsExactly("CANCEL A");
    assertThat(merchant.holdStatus("B")).isEqualTo("CONFIRMED");
    verify(paymentClient, never()).cancel(any());
    assertThat(cancelledMails()).isZero();
    assertThat(notices()).containsExactly("BOOKING_CONFIRMED", "CANCELLATION_REJECTED");

    // 다시 요청하면 새 멱등키라 저장된 거절을 다시 받지 않는다.
    Checkout done = cancel(150_000);
    assertThat(done.getStatus()).isEqualTo(CheckoutStatus.CANCELLED);
    assertThat(done.getCancelError()).isNull();
  }

  @Test
  void 항공만_취소되고_숙소가_거절하면_항공_몫을_환불하고_수동_확인으로_닫는다() {
    merchant.fail(Op.CANCEL, "B", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);

    Checkout done = cancel(150_000);

    assertThat(done.getStatus()).isEqualTo(CheckoutStatus.NEEDS_MANUAL_REVIEW);
    assertThat(done.getFailureCode()).isEqualTo(CheckoutErrorCode.CANCEL_INCOMPLETE.getCode());
    assertThat(done.getCancelError()).isEqualTo(MerchantErrorCode.REJECTED.getCode());
    assertThat(done.getRefundedAmount()).isEqualTo(100_000);
    assertThat(capturedRefund().cancelAmount()).isEqualTo(Money.krw(100_000));
    assertThat(ledgerService.customerDeposit(checkoutId)).isZero();
    assertThat(cancelledMails()).isZero();
    assertThat(notices()).containsExactly("BOOKING_CONFIRMED", "BOOKING_UNDER_REVIEW");
  }

  @Test
  void 확인한_금액보다_적게_돌려받으면_돌려받은_만큼_환불하고_수동_확인으로_닫는다() {
    merchant.refundFee("B", 5_000);

    Checkout done = cancel(150_000);

    assertThat(done.getStatus()).isEqualTo(CheckoutStatus.NEEDS_MANUAL_REVIEW);
    assertThat(done.getCancelError()).isEqualTo(CheckoutErrorCode.REFUND_CHANGED.getCode());
    assertThat(done.getRefundedAmount()).isEqualTo(145_000);
    assertThat(ledgerService.customerDeposit(checkoutId)).isZero();
  }

  // ---------------------------------------------------------------- 답하지 않을 때

  @Test
  void 판매자가_답하지_않으면_놓아두고_다음_차례에_같은_키로_이어_간다() {
    // 두 번(처음 + 재시도) 모두 처리됐지만 응답을 잃었다. 다음 차례에는 처리된 결과를 받는다.
    merchant.fail(Op.CANCEL, "A", Fault.AFTER, null, 2);

    Checkout waiting = cancel(150_000);
    assertThat(waiting.getStatus()).isEqualTo(CheckoutStatus.CANCELLING);
    assertThat(waiting.getLeaseOwner()).isNull();
    assertThat(cancelCalls())
        .as("숙소는 이어서 취소한다")
        .containsExactly("CANCEL A", "CANCEL A", "CANCEL B");
    verify(paymentClient, never()).cancel(any());
    assertThat(store.resumable(clock.instant())).contains(checkoutId);

    runner.run(checkoutId);

    assertThat(checkout().getStatus()).isEqualTo(CheckoutStatus.CANCELLED);
    assertThat(checkout().getRefundedAmount()).isEqualTo(150_000);
    assertThat(cancelCalls()).containsExactly("CANCEL A", "CANCEL A", "CANCEL B", "CANCEL A");
    assertThat(ledgerService.customerDeposit(checkoutId)).isZero();
  }

  @Test
  void 결과를_모르던_예약이_나중에_거절되면_취소됐을_수_있어_완료로_돌아가지_않는다() {
    merchant.fail(Op.CANCEL, "A", Fault.BEFORE, MerchantErrorCode.TIMEOUT, 2);
    merchant.fail(Op.CANCEL, "A", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);
    merchant.fail(Op.CANCEL, "B", Fault.BEFORE, MerchantErrorCode.TIMEOUT, 2);
    assertThat(cancel(150_000).getStatus()).isEqualTo(CheckoutStatus.CANCELLING);

    runner.run(checkoutId);

    assertThat(checkout().getStatus()).isEqualTo(CheckoutStatus.NEEDS_MANUAL_REVIEW);
    assertThat(checkout().getRefundedAmount()).as("취소된 숙소 몫은 돌려준다").isEqualTo(50_000);
  }

  @Test
  void 정한_횟수까지_답하지_않으면_수동_확인으로_멈춘다() {
    merchant.fail(
        Op.CANCEL,
        "A",
        Fault.BEFORE,
        MerchantErrorCode.UNAVAILABLE,
        CheckoutRunner.CANCEL_RUNS * 2);
    cancel(150_000);
    for (int run = 2; run < CheckoutRunner.CANCEL_RUNS; run++) {
      runner.run(checkoutId);
    }
    assertThat(checkout().getStatus()).isEqualTo(CheckoutStatus.CANCELLING);

    runner.run(checkoutId);

    assertThat(checkout().getStatus()).isEqualTo(CheckoutStatus.NEEDS_MANUAL_REVIEW);
    assertThat(checkout().getFailureCode())
        .isEqualTo(CheckoutErrorCode.CANCEL_INCOMPLETE.getCode());
    assertThat(checkout().getCancelError()).isEqualTo(MerchantErrorCode.UNAVAILABLE.getCode());
    assertThat(checkout().getRefundedAmount()).isEqualTo(50_000);
  }

  @Test
  void 결제사가_답하지_않으면_예약은_다시_취소하지_않고_환불만_이어_간다() {
    willThrow(new GeneralException(PaymentErrorCode.PG_TIMEOUT)).given(paymentClient).cancel(any());
    Checkout waiting = cancel(150_000);
    assertThat(waiting.getStatus()).isEqualTo(CheckoutStatus.CANCELLING);
    assertThat(waiting.getRefundedAmount()).isNull();
    // 결제사가 처리는 했고 웹훅이 먼저 왔다. 실행자가 끝낸 뒤 다시 받는다.
    assertError(this::paymentCancelledOutside, CheckoutErrorCode.INVALID_STATUS);

    doCallRealMethod().when(paymentClient).cancel(any());
    runner.run(checkoutId);

    assertThat(checkout().getStatus()).isEqualTo(CheckoutStatus.CANCELLED);
    assertThat(cancelCalls()).containsExactly("CANCEL A", "CANCEL B");
    paymentCancelledOutside();
    assertThat(checkout().getStatus()).as("우리가 한 환불이라 바뀌지 않는다").isEqualTo(CheckoutStatus.CANCELLED);
    assertThat(ledgerService.customerDeposit(checkoutId)).isZero();
  }

  @Test
  void 결제사가_환불을_거절하면_수동_확인으로_닫고_돌려줄_돈이_원장에_남는다() {
    willThrow(new GeneralException(PaymentErrorCode.CANCEL_AMOUNT_EXCEEDED))
        .given(paymentClient)
        .cancel(any());

    Checkout done = cancel(150_000);

    assertThat(done.getStatus()).isEqualTo(CheckoutStatus.NEEDS_MANUAL_REVIEW);
    assertThat(done.getCancelError()).isEqualTo(PaymentErrorCode.CANCEL_AMOUNT_EXCEEDED.getCode());
    assertThat(done.getRefundedAmount()).isNull();
    assertThat(ledgerService.customerDeposit(checkoutId)).isEqualTo(150_000);
  }

  @Test
  void lease를_넘겨받힌_실행자는_취소를_이어_가지_않는다() {
    merchant.beforeNext(
        Op.CANCEL,
        "A",
        () -> {
          clock.advance(Duration.ofMinutes(3));
          runner.run(checkoutId);
        });

    cancel(150_000);

    assertThat(checkout().getStatus()).isEqualTo(CheckoutStatus.CANCELLED);
    assertThat(ledger().stream().filter(entry("MERCHANT_REFUND", "A", 100_000)::equals)).hasSize(1);
    assertThat(ledgerService.customerDeposit(checkoutId)).isZero();
    assertThat(cancelledMails()).isEqualTo(1);
  }

  // ---------------------------------------------------------------- 받아들이는 조건

  @Test
  void 출발_전날까지만_취소할_수_있다() {
    clock.set(Instant.parse("2026-12-17T14:59:59Z"));
    assertThat(cancellationService.quote(userId, checkoutId).refundAmount()).isEqualTo(150_000);

    clock.set(Instant.parse("2026-12-17T15:00:00Z"));
    assertError(
        () -> cancellationService.quote(userId, checkoutId),
        CheckoutErrorCode.CANCEL_DEADLINE_PASSED);
    assertError(
        () -> store.startCancellation(userId, checkoutId, 0, clock.instant()),
        CheckoutErrorCode.CANCEL_DEADLINE_PASSED);
  }

  @Test
  void 취소는_한_번만_시작하고_남의_주문은_없는_주문과_같다() {
    assertError(
        () -> store.startCancellation(newUser(), checkoutId, 0, clock.instant()),
        CheckoutErrorCode.CHECKOUT_NOT_FOUND);
    store.startCancellation(userId, checkoutId, 150_000, clock.instant());
    assertError(
        () -> store.startCancellation(userId, checkoutId, 150_000, clock.instant()),
        CheckoutErrorCode.INVALID_STATUS);
    assertError(
        () -> cancellationService.quote(userId, checkoutId), CheckoutErrorCode.INVALID_STATUS);
  }

  @Test
  void 결제한_결제사가_지금_설정과_다르면_취소를_시작하지_않는다() {
    doReturn("toss").when(paymentClient).provider();

    assertError(
        () -> cancellationService.quote(userId, checkoutId), CheckoutErrorCode.REFUND_UNAVAILABLE);
    assertThat(checkout().getStatus()).isEqualTo(CheckoutStatus.COMPLETED);
  }

  @Test
  void 견적을_받지_못하면_판매자_오류를_그대로_알린다() {
    merchant.fail(Op.CANCEL_QUOTE, "B", Fault.BEFORE, MerchantErrorCode.UNAVAILABLE, 1);

    assertError(() -> cancellationService.quote(userId, checkoutId), MerchantErrorCode.UNAVAILABLE);
  }

  // ---------------------------------------------------------------- 도우미

  /** 취소를 시작하고 한 차례 이어 간다. */
  private Checkout cancel(long agreedRefund) {
    store.startCancellation(userId, checkoutId, agreedRefund, clock.instant());
    runner.run(checkoutId);
    return checkout();
  }

  private Checkout checkout() {
    return store.load(checkoutId).checkout();
  }

  private List<String> cancelCalls() {
    return merchant.calls().stream().filter(c -> c.startsWith("CANCEL ")).toList();
  }

  private PaymentClientReqDTO.Cancel capturedRefund() {
    var cancel = ArgumentCaptor.forClass(PaymentClientReqDTO.Cancel.class);
    verify(paymentClient).cancel(cancel.capture());
    return cancel.getValue();
  }

  private void paymentCancelledOutside() {
    CheckoutStore.Snapshot snapshot = store.load(checkoutId);
    publisher.publishEvent(
        new PaymentStatusChangedEvent(
            snapshot.checkout().getPublicId(),
            snapshot.step(CheckoutStepType.COLLECT, null).getExternalId(),
            PaymentStatusChangedEvent.Status.CANCELLED,
            Money.krw(150_000),
            clock.instant()));
  }

  private List<String> notices() {
    return jdbc.queryForList(
        "SELECT notification_type FROM notifications WHERE checkout_id = ? ORDER BY id",
        String.class,
        checkoutId);
  }

  private int cancelledMails() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM document_mails WHERE checkout_id = ? AND reason = 'CANCELLED'",
        Integer.class,
        checkoutId);
  }

  private List<Tuple> ledger() {
    return jdbc.query(
        "SELECT entry_type, merchant_id, amount FROM ledger_entries WHERE checkout_id = ? ORDER BY id",
        (rs, i) -> entry(rs.getString(1), rs.getString(2), rs.getLong(3)),
        checkoutId);
  }

  private static Tuple entry(String type, String merchantId, long amount) {
    return Tuple.tuple(type, merchantId, amount);
  }

  private static void assertError(Runnable call, BaseErrorCode expected) {
    assertThatThrownBy(call::run)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }

  /** 2026-12-18에 떠나는 완료된 예약. 항공 10만 원, 숙소 5만 원. */
  private long booked() {
    String customerKey = paymentMethodService.customerKey(userId);
    Long card =
        paymentMethodService
            .register(
                userId, new PaymentMethodReqDTO.Register("bln_" + UUID.randomUUID(), customerKey))
            .paymentMethodId();
    Long id =
        store
            .create(
                new StartCommand(userId, card, "도쿄 2박", "KRW", List.of(FLIGHT, STAY)),
                CheckoutService.newPublicId(),
                clock.instant())
            .checkout()
            .getId();
    LocalDate start = LocalDate.of(2026, 12, 18);
    LocalDate end = start.plusDays(2);
    tripRepository.save(
        new CheckoutTrip(
            id,
            901L,
            902L,
            "TYO",
            "도쿄",
            false,
            2,
            1,
            "대한항공",
            "ECONOMY",
            new CheckoutTrip.Leg(
                "KE 703", "ICN", "NRT", start.atTime(9, 10), start.atTime(11, 35), 145, 0),
            null,
            new CheckoutTrip.Stay("신주쿠 호텔", null, null, null, null, true, start, end),
            "목업카드",
            "1234"));
    runner.run(id);
    assertThat(checkoutService.get(userId, id).status()).isEqualTo("COMPLETED");
    return id;
  }

  private long newUser() {
    String sub = "cancel-" + UUID.randomUUID();
    Timestamp now = Timestamp.from(ClockOverride.T0);
    return jdbc.queryForObject(
        """
        INSERT INTO users (google_sub, email, name, created_at, updated_at, last_login_at)
        VALUES (?, ?, '취소', ?, ?, ?) RETURNING id
        """,
        Long.class,
        sub,
        sub + "@example.com",
        now,
        now,
        now);
  }
}
