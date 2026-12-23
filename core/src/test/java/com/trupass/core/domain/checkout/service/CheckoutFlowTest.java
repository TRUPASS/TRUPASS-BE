package com.trupass.core.domain.checkout.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.service.CheckoutService.CheckoutView;
import com.trupass.core.domain.checkout.service.CheckoutService.StartCommand;
import com.trupass.core.domain.checkout.service.CheckoutService.StartItem;
import com.trupass.core.domain.checkout.service.CheckoutService.StepView;
import com.trupass.core.domain.checkout.service.FakeMerchant.Fault;
import com.trupass.core.domain.checkout.service.FakeMerchant.Op;
import com.trupass.core.domain.ledger.service.LedgerService;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.event.PaymentStatusChangedEvent;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentChargeService;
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
  @Autowired PaymentChargeService paymentChargeService;
  @Autowired FakeMerchant merchant;
  @Autowired MutableClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired ApplicationEventPublisher publisher;
  @Autowired LedgerService ledgerService;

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
    CheckoutStore.Lease dead =
        store.claim(id, clock.instant(), clock.instant().plus(Duration.ofMinutes(2))).orElseThrow();
    var holdA = created.step(CheckoutStepType.HOLD, created.items().getFirst().getId());
    store.attempted(
        dead, holdA.getId(), clock.instant(), clock.instant().plus(Duration.ofMinutes(2)));
    merchant.hold(
        new MerchantClientReqDTO.Hold(
            "A", "A-1", 1, List.of(), new IdempotencyKey(holdA.getIdempotencyKey()), false));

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
        .isEmpty();
    assertThat(store.load(id).steps())
        .extracting(s -> s.getStatus())
        .containsOnly(CheckoutStepStatus.SUCCEEDED);
  }

  @Test
  void lease를_넘겨받힌_실행자는_완료된_주문을_실패로_적거나_되돌리지_않는다() {
    Long id =
        store
            .create(command(FLIGHT, STAY), "co_" + UUID.randomUUID(), clock.instant())
            .checkout()
            .getId();
    // 첫 실행자의 HOLD A 호출이 lease보다 오래 걸린다. 그사이 lease가 끝나 재개 작업이 넘겨받아 주문을 끝낸다. 그 뒤 첫 실행자의 호출이 실패로
    // 돌아온다.
    merchant.beforeNext(
        Op.HOLD,
        "A",
        () -> {
          clock.advance(Duration.ofMinutes(3));
          runner.run(id);
          throw new GeneralException(MerchantErrorCode.SOLD_OUT);
        });

    runner.run(id);

    CheckoutView done = checkoutService.get(userId, id);
    assertThat(done.status()).isEqualTo("COMPLETED");
    assertThat(done.failureCode()).isNull();
    assertThat(done.steps()).extracting(StepView::status).containsOnly("SUCCEEDED");
    assertThat(merchant.calls())
        .as("넘겨받은 실행자만 끝까지 가고, 첫 실행자는 해제 · 취소를 부르지 않는다")
        .containsExactly("HOLD A", "HOLD A", "HOLD B", "PAY A", "PAY B", "CONFIRM A", "CONFIRM B");
    verify(paymentClient, never()).cancel(any());
  }

  @Test
  void lease를_넘겨받힌_실행자는_시간_초과가_나도_같은_호출을_다시_부르지_않는다() {
    Long id =
        store
            .create(command(FLIGHT, STAY), "co_" + UUID.randomUUID(), clock.instant())
            .checkout()
            .getId();
    // 첫 실행자의 HOLD A가 lease보다 오래 걸리다 시간 초과로 돌아온다. 그사이 재개 작업이 넘겨받아 주문을 끝냈다.
    merchant.beforeNext(
        Op.HOLD,
        "A",
        () -> {
          clock.advance(Duration.ofMinutes(3));
          runner.run(id);
          throw new GeneralException(MerchantErrorCode.TIMEOUT);
        });

    runner.run(id);

    assertThat(checkoutService.get(userId, id).status()).isEqualTo("COMPLETED");
    assertThat(merchant.calls())
        .as("첫 실행자는 재시도하기 전에 넘겨받힌 것을 알고 멈춘다")
        .containsExactly("HOLD A", "HOLD A", "HOLD B", "PAY A", "PAY B", "CONFIRM A", "CONFIRM B");
  }

  @Test
  void 결제가_시간_초과된_뒤_카드가_지워져_재시도가_막혀도_되돌림_완료가_아니라_수동_확인에서_멈춘다() {
    // PG는 승인했지만 응답이 시간 초과로 끊겼고, 재시도 전에 사용자가 카드를 지웠다.
    doAnswer(
            invocation -> {
              invocation.callRealMethod();
              jdbc.update(
                  "update payment_methods set status = 'DELETED' where id = ?", paymentMethodId);
              throw new GeneralException(PaymentErrorCode.PG_TIMEOUT);
            })
        .when(paymentClient)
        .approveWithBillingKey(any());

    CheckoutView done = awaitEnd(checkoutService.start(command(FLIGHT)).checkoutId());

    assertThat(done.status())
        .as("승인됐을 수 있는 결제를 확인하지 못했으니 되돌림 완료로 닫지 않는다")
        .isEqualTo("NEEDS_MANUAL_REVIEW");
    assertThat(stepStatus(done, "COLLECT", "trupass")).isEqualTo("COMPENSATION_FAILED");
    assertThat(merchant.calls()).containsExactly("HOLD A", "RELEASE A");
  }

  @Test
  void lease를_잃은_실행자의_기록은_막히고_놓기는_새_실행자의_lease를_건드리지_않는다() {
    CheckoutStore.Snapshot created =
        store.create(command(FLIGHT), "co_" + UUID.randomUUID(), clock.instant());
    Long id = created.checkout().getId();
    Long holdStepId =
        created.step(CheckoutStepType.HOLD, created.items().getFirst().getId()).getId();
    CheckoutStore.Lease stale =
        store.claim(id, clock.instant(), clock.instant().plus(Duration.ofMinutes(2))).orElseThrow();
    clock.advance(Duration.ofMinutes(3));
    CheckoutStore.Lease fresh =
        store.claim(id, clock.instant(), clock.instant().plus(Duration.ofMinutes(2))).orElseThrow();

    assertThatThrownBy(() -> store.succeeded(stale, holdStepId, "h_x", clock.instant()))
        .isInstanceOf(LeaseLostException.class);
    assertThatThrownBy(() ->
            store.startCompensation(
                stale, CheckoutErrorCode.AMOUNT_MISMATCH.getCode(), clock.instant()))
        .isInstanceOf(LeaseLostException.class);
    assertThatThrownBy(() -> store.finish(stale, CheckoutStatus.COMPENSATED, clock.instant()))
        .isInstanceOf(LeaseLostException.class);
    store.releaseLease(stale);
    assertThat(store.resumable(clock.instant()))
        .as("이전 실행자가 놓아도 새 실행자의 lease는 그대로다")
        .doesNotContain(id);

    store.succeeded(fresh, holdStepId, "h_A_0", clock.instant());
    assertThat(store.load(id).checkout().getStatus()).isEqualTo(CheckoutStatus.IN_PROGRESS);
    assertThat(store.load(id).steps().getFirst().getStatus())
        .isEqualTo(CheckoutStepStatus.SUCCEEDED);
  }

  @Test
  void 결제를_부른_뒤_멈춘_주문에서_그사이_카드가_지워지면_되돌림_완료가_아니라_수동_확인에서_멈춘다() {
    CheckoutStore.Snapshot created =
        store.create(command(FLIGHT), "co_" + UUID.randomUUID(), clock.instant());
    Long id = created.checkout().getId();
    var hold = created.step(CheckoutStepType.HOLD, created.items().getFirst().getId());
    var collect = created.step(CheckoutStepType.COLLECT, null);
    // 첫 실행자가 HOLD를 끝내고 COLLECT를 불러 PG가 승인했지만, 결과를 적기 전에 꺼졌다.
    CheckoutStore.Lease dead =
        store.claim(id, clock.instant(), clock.instant().plus(Duration.ofMinutes(2))).orElseThrow();
    store.attempted(dead, hold.getId(), clock.instant(), clock.instant().plusSeconds(60));
    String holdId =
        merchant
            .hold(
                new MerchantClientReqDTO.Hold(
                    "A", "A-1", 1, List.of(), new IdempotencyKey(hold.getIdempotencyKey()), false))
            .holdId();
    store.succeeded(dead, hold.getId(), holdId, clock.instant());
    store.attempted(dead, collect.getId(), clock.instant(), clock.instant().plusSeconds(60));
    paymentChargeService.charge(
        userId,
        paymentMethodId,
        created.checkout().getPublicId(),
        created.checkout().getOrderName(),
        Money.krw(100_000),
        new IdempotencyKey(collect.getIdempotencyKey()));
    // 그사이 사용자가 카드를 지웠다.
    jdbc.update("update payment_methods set status = 'DELETED' where id = ?", paymentMethodId);

    clock.advance(Duration.ofMinutes(3));
    runner.run(id);

    CheckoutView done = checkoutService.get(userId, id);
    assertThat(done.status())
        .as("승인된 결제를 취소하지 못했으니 되돌림 완료로 닫지 않는다")
        .isEqualTo("NEEDS_MANUAL_REVIEW");
    assertThat(stepStatus(done, "COLLECT", "trupass")).isEqualTo("COMPENSATION_FAILED");
    assertThat(merchant.calls()).containsExactly("HOLD A", "RELEASE A");
  }

  // ---------------------------------------------------------------- 결제사 웹훅

  @Test
  void 완료된_주문의_결제가_밖에서_취소되면_원장에_적고_수동_확인으로_돌린다() {
    Long id = checkoutService.start(command(FLIGHT, STAY)).checkoutId();
    CheckoutView completed = awaitEnd(id);
    assertThat(completed.status()).isEqualTo("COMPLETED");

    publisher.publishEvent(
        new PaymentStatusChangedEvent(
            store.load(id).checkout().getPublicId(),
            "pay_x",
            PaymentStatusChangedEvent.Status.APPROVED,
            null,
            clock.instant()));
    assertThat(checkoutService.get(userId, id).status()).isEqualTo("COMPLETED");

    // 밖에서 두 번에 나눠 취소했고, 첫 웹훅은 두 번 왔다.
    publisher.publishEvent(cancelled(id, 40_000));
    publisher.publishEvent(cancelled(id, 40_000));
    publisher.publishEvent(cancelled(id, 150_000));

    CheckoutView flagged = checkoutService.get(userId, id);
    assertThat(flagged.status()).isEqualTo("NEEDS_MANUAL_REVIEW");
    assertThat(flagged.failureCode())
        .isEqualTo(CheckoutErrorCode.PAYMENT_CANCELLED_OUTSIDE.getCode());
    assertThat(flagged.finishedAt()).isEqualTo(completed.finishedAt());
    assertThat(merchant.calls()).as("예약을 자동으로 취소하지 않는다").doesNotContain("CANCEL A", "CANCEL B");
    assertThat(ledger(id))
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 150_000),
            entry("MERCHANT_PAYMENT", "A", 100_000),
            entry("MERCHANT_PAYMENT", "B", 50_000),
            entry("CUSTOMER_REFUND", "trupass", 40_000),
            entry("CUSTOMER_REFUND", "trupass", 110_000));
    assertThat(ledgerService.customerDeposit(id)).as("판매자에게 준 만큼 손해다").isEqualTo(-150_000);
  }

  @Test
  void 우리가_되돌린_결제의_취소_웹훅은_주문과_원장을_바꾸지_않는다() {
    merchant.fail(Op.PAY, "A", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);
    Long id = checkoutService.start(command(FLIGHT)).checkoutId();
    CheckoutView compensated = awaitEnd(id);
    assertThat(compensated.status()).isEqualTo("COMPENSATED");
    List<Tuple> before = ledger(id);

    publisher.publishEvent(cancelled(id, 100_000));

    assertThat(checkoutService.get(userId, id)).isEqualTo(compensated);
    assertThat(ledger(id)).isEqualTo(before);
  }

  @Test
  void 취소는_됐는데_응답을_잃은_환불은_웹훅이_와서_원장에_적힌다() {
    merchant.fail(Op.PAY, "A", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);
    willThrow(new GeneralException(PaymentErrorCode.PG_TIMEOUT)).given(paymentClient).cancel(any());
    Long id = checkoutService.start(command(FLIGHT)).checkoutId();
    assertThat(awaitEnd(id).status()).isEqualTo("NEEDS_MANUAL_REVIEW");
    assertThat(ledgerService.customerDeposit(id)).as("돌려줬는지 모르는 돈").isEqualTo(100_000);

    publisher.publishEvent(cancelled(id, 100_000));

    assertThat(ledgerService.customerDeposit(id)).isZero();
    assertThat(checkoutService.get(userId, id).status()).isEqualTo("NEEDS_MANUAL_REVIEW");
  }

  @Test
  void 진행_중이거나_되돌리는_중인_주문의_취소_웹훅은_나중에_다시_받는다() {
    CheckoutStore.Snapshot created =
        store.create(command(FLIGHT), "co_" + UUID.randomUUID(), clock.instant());
    Long id = created.checkout().getId();
    String publicId = created.checkout().getPublicId();

    // PG는 승인했지만 COLLECT의 결제 키를 아직 적지 못했다.
    assertError(
        () -> publisher.publishEvent(cancelled(publicId, "pay_early", 100_000)),
        CheckoutErrorCode.INVALID_STATUS);

    CheckoutStore.Lease lease =
        store.claim(id, clock.instant(), clock.instant().plusSeconds(60)).orElseThrow();
    store.succeeded(
        lease, created.step(CheckoutStepType.COLLECT, null).getId(), "pay_early", clock.instant());
    store.startCompensation(lease, "TEST", clock.instant());
    assertError(
        () -> publisher.publishEvent(cancelled(publicId, "pay_early", 100_000)),
        CheckoutErrorCode.INVALID_STATUS);
    assertThat(ledger(id)).containsExactly(entry("CUSTOMER_PAYMENT", "trupass", 100_000));
  }

  @Test
  void 모르는_주문이나_그_주문의_결제가_아닌_취소_웹훅은_무시한다() {
    Long id = checkoutService.start(command(FLIGHT)).checkoutId();
    assertThat(awaitEnd(id).status()).isEqualTo("COMPLETED");

    publisher.publishEvent(cancelled("co_unknown", "pay_unknown", 100_000));
    publisher.publishEvent(
        cancelled(store.load(id).checkout().getPublicId(), "pay_other", 100_000));

    assertThat(checkoutService.get(userId, id).status()).isEqualTo("COMPLETED");
  }

  @Test
  void 다른_결제사로_결제한_주문은_이어_가지_않고_설정을_되돌리면_이어_간다() {
    Long id =
        store
            .create(command(FLIGHT), "co_" + UUID.randomUUID(), clock.instant())
            .checkout()
            .getId();
    doReturn("toss").when(paymentClient).provider();

    assertThat(store.resumable(clock.instant())).doesNotContain(id);
    assertThat(store.runningOnOtherProvider()).isPositive();
    runner.run(id);
    assertThat(checkoutService.get(userId, id).status()).isEqualTo("IN_PROGRESS");
    assertThat(merchant.calls()).isEmpty();

    doReturn("mock").when(paymentClient).provider();
    assertThat(store.resumable(clock.instant())).contains(id);
    runner.run(id);
    assertThat(checkoutService.get(userId, id).status()).isEqualTo("COMPLETED");
  }

  private PaymentStatusChangedEvent cancelled(
      String publicId, String paymentId, long cancelledTotal) {
    return new PaymentStatusChangedEvent(
        publicId,
        paymentId,
        PaymentStatusChangedEvent.Status.CANCELLED,
        Money.krw(cancelledTotal),
        clock.instant());
  }

  private PaymentStatusChangedEvent cancelled(Long checkoutId, long cancelledTotal) {
    CheckoutStore.Snapshot snapshot = store.load(checkoutId);
    return cancelled(
        snapshot.checkout().getPublicId(),
        snapshot.step(CheckoutStepType.COLLECT, null).getExternalId(),
        cancelledTotal);
  }

  // ---------------------------------------------------------------- 원장

  @Test
  void 완료된_주문은_결제와_판매자_지급이_원장에_남고_맡은_돈이_0이다() {
    Long id = checkoutService.start(command(FLIGHT, STAY)).checkoutId();
    assertThat(awaitEnd(id).status()).isEqualTo("COMPLETED");

    assertThat(ledger(id))
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 150_000),
            entry("MERCHANT_PAYMENT", "A", 100_000),
            entry("MERCHANT_PAYMENT", "B", 50_000));
    assertThat(ledgerService.customerDeposit(id)).isZero();
    assertThat(
            jdbc.queryForList(
                "select debit_account || '>' || credit_account from ledger_entries"
                    + " where checkout_id = ? order by id",
                String.class,
                id))
        .containsExactly(
            "PG_RECEIVABLE>CUSTOMER_DEPOSIT",
            "CUSTOMER_DEPOSIT>MERCHANT_BALANCE",
            "CUSTOMER_DEPOSIT>MERCHANT_BALANCE");
  }

  @Test
  void 되돌린_주문은_결제와_환불이_모두_남고_맡은_돈이_0이다() {
    merchant.fail(Op.PAY, "B", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);
    Long id = checkoutService.start(command(FLIGHT, STAY)).checkoutId();
    assertThat(awaitEnd(id).status()).isEqualTo("COMPENSATED");

    assertThat(ledger(id))
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 150_000),
            entry("MERCHANT_PAYMENT", "A", 100_000),
            entry("MERCHANT_REFUND", "A", 100_000),
            entry("CUSTOMER_REFUND", "trupass", 150_000));
    assertThat(ledgerService.customerDeposit(id)).isZero();
  }

  @Test
  void 결제_전에_멈춘_주문은_원장에_아무것도_남기지_않는다() {
    merchant.fail(Op.HOLD, "A", Fault.BEFORE, MerchantErrorCode.SOLD_OUT, 1);
    Long id = checkoutService.start(command(FLIGHT)).checkoutId();
    assertThat(awaitEnd(id).status()).isEqualTo("COMPENSATED");

    assertThat(ledger(id)).isEmpty();
  }

  @Test
  void 결과를_모르는_단계를_다시_부를_때는_앞서_불렀을_수_있다고_알린다() {
    merchant.fail(Op.HOLD, "A", Fault.AFTER, null, 1);
    merchant.fail(Op.PAY, "B", Fault.BEFORE, MerchantErrorCode.UNAVAILABLE, 1);
    Long id = checkoutService.start(command(FLIGHT, STAY)).checkoutId();

    assertThat(awaitEnd(id).status()).isEqualTo("COMPLETED");
    assertThat(merchant.repeats()).containsExactly("HOLD A", "PAY B");
  }

  @Test
  void 되돌리며_취소_응답을_잃으면_확정을_다시_부르지_않고_같은_예약을_취소한다() {
    merchant.fail(Op.CONFIRM, "A", Fault.AFTER, null, 2);
    merchant.fail(Op.CANCEL, "A", Fault.AFTER, null, 1);
    Long id = checkoutService.start(command(FLIGHT)).checkoutId();

    assertThat(awaitEnd(id).status()).isEqualTo("COMPENSATED");
    assertThat(merchant.calls())
        .containsExactly(
            "HOLD A", "PAY A", "CONFIRM A", "CONFIRM A", "CONFIRM A", "CANCEL A", "CANCEL A");
    assertThat(ledgerService.customerDeposit(id)).isZero();
  }

  @Test
  void 보냈는지_모르던_대금을_돌려받으면_지급과_환불을_함께_적는다() {
    merchant.fail(Op.PAY, "A", Fault.AFTER, MerchantErrorCode.TIMEOUT, 2);
    Long id = checkoutService.start(command(FLIGHT)).checkoutId();
    assertThat(awaitEnd(id).status()).isEqualTo("COMPENSATED");

    assertThat(ledger(id))
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 100_000),
            entry("MERCHANT_PAYMENT", "A", 100_000),
            entry("MERCHANT_REFUND", "A", 100_000),
            entry("CUSTOMER_REFUND", "trupass", 100_000));
  }

  @Test
  void 판매자가_수수료를_떼고_돌려주면_되돌림_완료가_아니라_수동_확인으로_닫는다() {
    merchant.refundFee("A", 10_000);
    merchant.fail(Op.PAY, "B", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);
    Long id = checkoutService.start(command(FLIGHT, STAY)).checkoutId();

    CheckoutView done = awaitEnd(id);

    assertThat(done.status()).isEqualTo("NEEDS_MANUAL_REVIEW");
    assertThat(done.failureCode())
        .as("먼저 실패한 단계의 코드를 남긴다")
        .isEqualTo(MerchantErrorCode.REJECTED.getCode());
    assertThat(ledgerService.customerDeposit(id)).isEqualTo(-10_000);
  }

  @Test
  void 원장이_생기기_전에_결제된_주문을_이어_가면_빠진_기록을_채우고_닫는다() {
    CheckoutStore.Snapshot created =
        store.create(command(FLIGHT, STAY), "co_" + UUID.randomUUID(), clock.instant());
    Long id = created.checkout().getId();
    CheckoutStore.Lease old =
        store.claim(id, clock.instant(), clock.instant().plusSeconds(60)).orElseThrow();
    created
        .steps()
        .forEach(s -> store.succeeded(old, s.getId(), "x_" + s.getId(), clock.instant()));
    jdbc.update("delete from ledger_entries where checkout_id = ?", id);

    clock.advance(Duration.ofMinutes(3));
    runner.run(id);

    assertThat(checkoutService.get(userId, id).status()).isEqualTo("COMPLETED");
    assertThat(ledger(id))
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 150_000),
            entry("MERCHANT_PAYMENT", "A", 100_000),
            entry("MERCHANT_PAYMENT", "B", 50_000));
  }

  @Test
  void 원장이_생기기_전에_끝난_주문이_밖에서_취소되면_결제와_지급도_함께_채운다() {
    Long id = checkoutService.start(command(FLIGHT)).checkoutId();
    assertThat(awaitEnd(id).status()).isEqualTo("COMPLETED");
    jdbc.update("delete from ledger_entries where checkout_id = ?", id);

    publisher.publishEvent(cancelled(id, 100_000));

    assertThat(ledger(id))
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 100_000),
            entry("MERCHANT_PAYMENT", "A", 100_000),
            entry("CUSTOMER_REFUND", "trupass", 100_000));
  }

  @Test
  void 되돌리기_전에_밖에서_일부가_취소됐어도_지금까지_취소된_전부를_적는다() {
    CheckoutStore.Snapshot created =
        store.create(command(FLIGHT), "co_" + UUID.randomUUID(), clock.instant());
    Long id = created.checkout().getId();
    merchant.beforeNext(
        Op.PAY,
        "A",
        () -> {
          paymentChargeService.cancel(
              store.load(id).step(CheckoutStepType.COLLECT, null).getExternalId(),
              Money.krw(30_000),
              "결제사 화면에서 취소",
              new IdempotencyKey("outside-" + id));
          throw new GeneralException(MerchantErrorCode.REJECTED);
        });

    runner.run(id);

    assertThat(checkoutService.get(userId, id).status()).isEqualTo("COMPENSATED");
    assertThat(ledger(id))
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 100_000),
            entry("CUSTOMER_REFUND", "trupass", 100_000));
  }

  @Test
  void 결제_키를_끝내_모르는_주문도_결제사가_취소를_알려_오면_결제와_취소를_함께_적는다() {
    doAnswer(
            invocation -> {
              invocation.callRealMethod();
              jdbc.update(
                  "update payment_methods set status = 'DELETED' where id = ?", paymentMethodId);
              throw new GeneralException(PaymentErrorCode.PG_TIMEOUT);
            })
        .when(paymentClient)
        .approveWithBillingKey(any());
    Long id = checkoutService.start(command(FLIGHT)).checkoutId();
    assertThat(awaitEnd(id).status()).isEqualTo("NEEDS_MANUAL_REVIEW");
    assertThat(ledger(id)).isEmpty();
    String publicId = store.load(id).checkout().getPublicId();

    publisher.publishEvent(cancelled(publicId, "pay_found", 40_000));
    publisher.publishEvent(cancelled(publicId, "pay_found", 100_000));

    assertThat(ledger(id))
        .containsExactly(
            entry("CUSTOMER_PAYMENT", "trupass", 100_000),
            entry("CUSTOMER_REFUND", "trupass", 40_000),
            entry("CUSTOMER_REFUND", "trupass", 60_000));
    assertThat(ledgerService.customerDeposit(id)).isZero();
    assertThat(checkoutService.get(userId, id).status())
        .as("원장이 맞아도 사람이 확인하고 푼다")
        .isEqualTo("NEEDS_MANUAL_REVIEW");
  }

  private List<Tuple> ledger(Long checkoutId) {
    return jdbc.query(
        "select entry_type, merchant_id, amount from ledger_entries where checkout_id = ? order by"
            + " id",
        (rs, i) -> entry(rs.getString(1), rs.getString(2), rs.getLong(3)),
        checkoutId);
  }

  private static Tuple entry(String type, String merchantId, long amount) {
    return Tuple.tuple(type, merchantId, amount);
  }

  // ---------------------------------------------------------------- 입력 · 권한

  @Test
  void 판매자가_다른_통화로_자리를_잡으면_결제_전에_멈추고_자리를_해제한다() {
    CheckoutView done =
        awaitEnd(
            checkoutService
                .start(new StartCommand(userId, paymentMethodId, "도쿄 여행", "USD", List.of(FLIGHT)))
                .checkoutId());

    assertThat(done.status()).isEqualTo("COMPENSATED");
    assertThat(done.failureCode()).isEqualTo(CheckoutErrorCode.AMOUNT_MISMATCH.getCode());
    assertThat(stepStatus(done, "COLLECT", "trupass")).isEqualTo("PENDING");
    assertThat(merchant.calls()).containsExactly("HOLD A", "RELEASE A");
    verify(paymentClient, never()).approveWithBillingKey(any());
  }

  @Test
  void 결제사가_결제_취소를_못_하면_주문을_시작하지_않는다() {
    doReturn(false).when(paymentClient).supportsCancel();

    assertError(
        () -> checkoutService.start(command(FLIGHT)), CheckoutErrorCode.PAYMENT_CANCEL_UNSUPPORTED);
    assertThat(merchant.calls()).isEmpty();
  }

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
