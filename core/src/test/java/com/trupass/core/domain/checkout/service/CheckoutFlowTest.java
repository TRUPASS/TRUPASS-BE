package com.trupass.core.domain.checkout.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.checkout.entity.enums.CheckoutStepStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.service.CheckoutService.CheckoutView;
import com.trupass.core.domain.checkout.service.CheckoutService.StartCommand;
import com.trupass.core.domain.checkout.service.CheckoutService.StartItem;
import com.trupass.core.domain.checkout.service.CheckoutService.StepView;
import com.trupass.core.domain.checkout.service.FakeMerchant.Fault;
import com.trupass.core.domain.checkout.service.FakeMerchant.Op;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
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
 * 주문 진행 전체: 실제 DB와 Mock PG, 판매자는 {@link FakeMerchant}. 정상 완료, 단계별 실패 주입, 되돌리기 실패(수동 확인), 결과를 모르는
 * 실패의 같은 키 재확인, 서버가 꺼진 뒤 재개를 본다.
 */
@SpringBootTest(properties = "trupass.checkout.resume-enabled=false")
@Testcontainers
@Import({ClockOverride.class, CheckoutFlowTest.FakeMerchantConfig.class})
class CheckoutFlowTest {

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

  /** Mock PG가 카드 거절로 보는 금액. */
  private static final long PG_REJECT_AMOUNT = 999_999;

  private static final StartItem FLIGHT =
      new StartItem("A", "A-1", OfferCategory.FLIGHT, "인천→나리타", 1, 100_000);
  private static final StartItem STAY =
      new StartItem("B", "B-1", OfferCategory.STAY, "도쿄 호텔 2박", 1, 50_000);

  @Autowired CheckoutService checkoutService;
  @Autowired CheckoutStore store;
  @Autowired CheckoutRunner runner;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired FakeMerchant merchant;
  @Autowired MutableClock clock;
  @Autowired JdbcTemplate jdbc;

  @MockitoSpyBean PaymentClient paymentClient;

  private long userId;
  private long paymentMethodId;

  @BeforeEach
  void setUp() {
    clock.set(ClockOverride.T0);
    merchant.reset();
    merchant.offer("A-1", 100_000);
    merchant.offer("B-1", 50_000);
    userId = newUser();
    paymentMethodId = newCard(userId);
  }

  // ---------------------------------------------------------------- 정상

  @Test
  void 모든_단계가_성공하면_COMPLETED이고_판매자를_정해진_순서로_부른다() {
    CheckoutView started = checkoutService.start(command(FLIGHT, STAY));
    assertThat(started.status()).isEqualTo("IN_PROGRESS");
    assertThat(started.totalAmount()).isEqualTo(150_000);

    CheckoutView done = awaitEnd(started.checkoutId());

    assertThat(done.status()).isEqualTo("COMPLETED");
    assertThat(done.failureCode()).isNull();
    assertThat(done.finishedAt()).isNotNull();
    assertThat(done.steps())
        .extracting(StepView::type, StepView::merchantId, StepView::status)
        .containsExactly(
            step("HOLD", "A", "SUCCEEDED"),
            step("HOLD", "B", "SUCCEEDED"),
            step("COLLECT", "trupass", "SUCCEEDED"),
            step("PAY", "A", "SUCCEEDED"),
            step("PAY", "B", "SUCCEEDED"),
            step("CONFIRM", "A", "SUCCEEDED"),
            step("CONFIRM", "B", "SUCCEEDED"));
    assertThat(merchant.calls())
        .containsExactly("HOLD A", "HOLD B", "PAY A", "PAY B", "CONFIRM A", "CONFIRM B");
    var charge = ArgumentCaptor.forClass(PaymentClientReqDTO.ApproveWithBillingKey.class);
    verify(paymentClient).approveWithBillingKey(charge.capture());
    assertThat(charge.getValue().amount()).isEqualTo(Money.krw(150_000));
    verify(paymentClient, never()).cancel(any());
  }

  // ---------------------------------------------------------------- 앞으로 가다 실패

  @Test
  void HOLD가_품절이면_잡아_둔_자리를_해제하고_결제하지_않는다() {
    merchant.fail(Op.HOLD, "B", Fault.BEFORE, MerchantErrorCode.SOLD_OUT, 1);

    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT, STAY)).checkoutId());

    assertThat(done.status()).isEqualTo("COMPENSATED");
    assertThat(done.failureCode()).isEqualTo(MerchantErrorCode.SOLD_OUT.getCode());
    assertThat(merchant.calls()).containsExactly("HOLD A", "HOLD B", "RELEASE A");
    assertThat(merchant.holdStatus("A")).isEqualTo("RELEASED");
    assertThat(stepStatus(done, "HOLD", "A")).isEqualTo("COMPENSATED");
    verify(paymentClient, never()).approveWithBillingKey(any());
  }

  @Test
  void 카드가_거절되면_자리를_해제한다() {
    merchant.offer("A-1", PG_REJECT_AMOUNT);
    StartItem rejected =
        new StartItem("A", "A-1", OfferCategory.FLIGHT, "인천→나리타", 1, PG_REJECT_AMOUNT);

    CheckoutView done = awaitEnd(checkoutService.start(command(rejected)).checkoutId());

    assertThat(done.status()).isEqualTo("COMPENSATED");
    assertThat(done.failureCode()).isEqualTo(PaymentErrorCode.PAYMENT_REJECTED.getCode());
    assertThat(merchant.calls()).containsExactly("HOLD A", "RELEASE A");
    verify(paymentClient, never()).cancel(any());
  }

  @Test
  void 판매자_금액이_주문_금액보다_높으면_멈추고_자리를_해제한다() {
    merchant.offer("B-1", 70_000);

    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT, STAY)).checkoutId());

    assertThat(done.status()).isEqualTo("COMPENSATED");
    assertThat(done.failureCode()).isEqualTo(CheckoutErrorCode.AMOUNT_MISMATCH.getCode());
    assertThat(merchant.calls()).containsExactly("HOLD A", "HOLD B", "RELEASE B", "RELEASE A");
    verify(paymentClient, never()).approveWithBillingKey(any());
  }

  @Test
  void 대금을_보낸_뒤_확정이_끝내_안_되면_예약을_확정_취소해_돌려받고_결제를_전부_취소한다() {
    // 확정이 두 번(처음 + 재시도) 시간 초과로 끝난다. 되돌릴 때 같은 키로 다시 부르면 그때는 확정된다.
    merchant.fail(Op.CONFIRM, "B", Fault.BEFORE, MerchantErrorCode.TIMEOUT, 2);

    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT, STAY)).checkoutId());

    assertThat(done.status()).isEqualTo("COMPENSATED");
    assertThat(done.failureCode()).isEqualTo(MerchantErrorCode.TIMEOUT.getCode());
    assertThat(merchant.calls())
        .containsExactly(
            "HOLD A",
            "HOLD B",
            "PAY A",
            "PAY B",
            "CONFIRM A",
            "CONFIRM B",
            "CONFIRM B",
            "CONFIRM B",
            "CANCEL B",
            "CANCEL A");
    assertThat(merchant.holdStatus("A")).isEqualTo("CANCELLED");
    assertThat(merchant.holdStatus("B")).isEqualTo("CANCELLED");
    PaymentClientReqDTO.Cancel cancel = capturedCancel();
    assertThat(cancel.cancelAmount()).as("전체 취소").isNull();
    assertThat(done.steps())
        .filteredOn(s -> !s.type().equals("COLLECT"))
        .extracting(StepView::status)
        .containsOnly("COMPENSATED");
  }

  // ---------------------------------------------------------------- 되돌리기 실패

  @Test
  void 판매자_환불이_재시도까지_실패하면_그_몫만_빼고_부분_취소한_뒤_수동_확인에서_멈춘다() {
    // 확정을 판매자가 거절한다(4xx라 같은 키로 다시 불러도 같은 거절). 대금은 갔는데 예약을 취소할 길이 없다.
    merchant.fail(Op.CONFIRM, "B", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);

    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT, STAY)).checkoutId());

    assertThat(done.status()).isEqualTo("NEEDS_MANUAL_REVIEW");
    assertThat(done.failureCode()).isEqualTo(MerchantErrorCode.REJECTED.getCode());
    assertThat(stepStatus(done, "PAY", "B")).isEqualTo("COMPENSATION_FAILED");
    assertThat(stepStatus(done, "COLLECT", "trupass")).isEqualTo("COMPENSATED");
    assertThat(merchant.holdStatus("A")).isEqualTo("CANCELLED");
    PaymentClientReqDTO.Cancel cancel = capturedCancel();
    assertThat(cancel.cancelAmount()).as("A 몫만 돌려준다").isEqualTo(Money.krw(100_000));
  }

  @Test
  void 결제_취소가_재시도까지_실패하면_수동_확인에서_멈춘다() {
    // 판매자 환불은 되지만(확정 시간 초과 → 되돌릴 때 확정 · 취소) PG 취소가 계속 실패한다.
    merchant.fail(Op.CONFIRM, "A", Fault.BEFORE, MerchantErrorCode.TIMEOUT, 2);
    willThrow(new GeneralException(PaymentErrorCode.PG_UNAVAILABLE))
        .given(paymentClient)
        .cancel(any());

    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT)).checkoutId());

    assertThat(done.status()).isEqualTo("NEEDS_MANUAL_REVIEW");
    assertThat(stepStatus(done, "COLLECT", "trupass")).isEqualTo("COMPENSATION_FAILED");
    assertThat(merchant.holdStatus("A")).isEqualTo("CANCELLED");
    verify(paymentClient, times(CheckoutRunner.COMPENSATION_ATTEMPTS)).cancel(any());
  }

  // ---------------------------------------------------------------- 결과를 모르는 실패

  @Test
  void 처리된_뒤_응답만_잃은_HOLD는_같은_키로_다시_불러_자리를_한_번만_잡는다() {
    merchant.fail(Op.HOLD, "A", Fault.AFTER, null, 1);

    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT)).checkoutId());

    assertThat(done.status()).isEqualTo("COMPLETED");
    assertThat(merchant.calls()).containsExactly("HOLD A", "HOLD A", "PAY A", "CONFIRM A");
    assertThat(merchant.holdCount("A")).isEqualTo(1);
  }

  @Test
  void 끝내_결과를_모르는_HOLD는_되돌릴_때_같은_키로_확인해_자리를_해제한다() {
    merchant.fail(Op.HOLD, "B", Fault.AFTER, null, 2);

    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT, STAY)).checkoutId());

    assertThat(done.status()).isEqualTo("COMPENSATED");
    assertThat(done.failureCode()).isEqualTo(MerchantErrorCode.TIMEOUT.getCode());
    assertThat(merchant.holdCount("B")).isEqualTo(1);
    assertThat(merchant.holdStatus("B")).isEqualTo("RELEASED");
    assertThat(merchant.holdStatus("A")).isEqualTo("RELEASED");
  }

  // ---------------------------------------------------------------- 재개

  @Test
  void 다른_실행자가_맡은_주문은_건드리지_않고_lease가_끝나면_이어서_끝낸다() {
    CheckoutStore.Snapshot created =
        store.create(command(FLIGHT, STAY), "co_" + UUID.randomUUID(), clock.instant());
    Long id = created.checkout().getId();
    // 실행자가 주문을 맡고 HOLD A를 부른 직후(판매자는 처리했다) 꺼졌다.
    assertThat(store.claim(id, clock.instant(), clock.instant().plus(Duration.ofMinutes(2))))
        .isTrue();
    var holdA = created.step(CheckoutStepType.HOLD, created.items().getFirst().getId());
    store.attempted(holdA.getId(), clock.instant(), clock.instant().plus(Duration.ofMinutes(2)));
    merchant.hold(
        new MerchantClientReqDTO.Hold(
            "A", "A-1", 1, new IdempotencyKey(holdA.getIdempotencyKey())));

    runner.run(id);
    assertThat(checkoutService.get(userId, id).status())
        .as("lease가 살아 있으면 맡지 않는다")
        .isEqualTo("IN_PROGRESS");
    assertThat(store.resumable(clock.instant())).doesNotContain(id);

    clock.advance(Duration.ofMinutes(3));
    assertThat(store.resumable(clock.instant())).contains(id);
    runner.run(id);

    CheckoutView done = checkoutService.get(userId, id);
    assertThat(done.status()).isEqualTo("COMPLETED");
    assertThat(merchant.holdCount("A")).as("같은 키라 자리를 다시 잡지 않는다").isEqualTo(1);
    assertThat(store.claim(id, clock.instant(), clock.instant().plusSeconds(60)))
        .as("끝난 주문은 맡지 않는다")
        .isFalse();
    assertThat(store.load(id).steps())
        .extracting(s -> s.getStatus())
        .containsOnly(CheckoutStepStatus.SUCCEEDED);
  }

  // ---------------------------------------------------------------- 입력 · 권한

  @Test
  void 진행_중인_주문이_있으면_새_주문을_막는다() {
    store.create(command(FLIGHT), "co_" + UUID.randomUUID(), clock.instant());

    assertError(() -> checkoutService.start(command(STAY)), CheckoutErrorCode.ALREADY_RUNNING);
  }

  @Test
  void 항목이_비었거나_판매자가_겹치거나_금액이_0이면_거절한다() {
    assertError(() -> checkoutService.start(command()), CheckoutErrorCode.INVALID_ITEMS);
    assertError(
        () ->
            checkoutService.start(
                command(FLIGHT, new StartItem("A", "A-2", OfferCategory.FLIGHT, "x", 1, 10))),
        CheckoutErrorCode.INVALID_ITEMS);
    assertError(
        () ->
            checkoutService.start(
                command(new StartItem("A", "A-1", OfferCategory.FLIGHT, "x", 1, 0))),
        CheckoutErrorCode.INVALID_ITEMS);
  }

  @Test
  void 내_카드가_아니면_주문을_만들지_않는다() {
    long other = newUser();
    long othersCard = newCard(other);

    assertError(
        () ->
            checkoutService.start(
                new StartCommand(userId, othersCard, "도쿄 여행", "KRW", List.of(FLIGHT))),
        PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND);
  }

  @Test
  void 남의_주문은_없는_주문과_같다() {
    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT)).checkoutId());
    long other = newUser();

    assertError(
        () -> checkoutService.get(other, done.checkoutId()), CheckoutErrorCode.CHECKOUT_NOT_FOUND);
  }

  // ---------------------------------------------------------------- 도우미

  private StartCommand command(StartItem... items) {
    return new StartCommand(userId, paymentMethodId, "도쿄 여행", "KRW", List.of(items));
  }

  private CheckoutView awaitEnd(Long checkoutId) {
    long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
    while (true) {
      CheckoutView view = checkoutService.get(userId, checkoutId);
      if (!Set.of("IN_PROGRESS", "COMPENSATING").contains(view.status())) {
        return view;
      }
      if (System.nanoTime() > deadline) {
        throw new AssertionError("주문이 끝나지 않았다: " + view);
      }
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
    }
  }

  private PaymentClientReqDTO.Cancel capturedCancel() {
    var cancel = ArgumentCaptor.forClass(PaymentClientReqDTO.Cancel.class);
    verify(paymentClient).cancel(cancel.capture());
    return cancel.getValue();
  }

  private static String stepStatus(CheckoutView view, String type, String merchantId) {
    return view.steps().stream()
        .filter(s -> s.type().equals(type) && s.merchantId().equals(merchantId))
        .map(StepView::status)
        .findFirst()
        .orElseThrow();
  }

  private static Tuple step(String type, String merchant, String status) {
    return Tuple.tuple(type, merchant, status);
  }

  private static void assertError(Runnable call, BaseErrorCode expected) {
    assertThatThrownBy(call::run)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }

  private long newUser() {
    String sub = "checkout-" + UUID.randomUUID();
    Timestamp now = Timestamp.from(Instant.now());
    return jdbc.queryForObject(
        """
        INSERT INTO users (google_sub, email, name, created_at, updated_at, last_login_at)
        VALUES (?, ?, '주문', ?, ?, ?) RETURNING id
        """,
        Long.class,
        sub,
        sub + "@example.com",
        now,
        now,
        now);
  }

  /** Mock PG에서 billing key를 받아 카드를 등록한다(billing key는 암호화해 저장되므로 서비스로 넣는다). */
  private long newCard(long user) {
    String customerKey = paymentMethodService.customerKey(user);
    return paymentMethodService
        .register(user, new PaymentMethodReqDTO.Register("bln_" + UUID.randomUUID(), customerKey))
        .paymentMethodId();
  }
}
