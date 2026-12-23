package com.trupass.core.domain.reconciliation.service;

import com.trupass.core.domain.checkout.service.CheckoutOrderService;
import com.trupass.core.domain.checkout.service.CheckoutOrderService.Order;
import com.trupass.core.domain.ledger.service.LedgerService;
import com.trupass.core.domain.ledger.service.LedgerService.CustomerTotals;
import com.trupass.core.domain.payment.service.PaymentRecordService;
import com.trupass.core.domain.payment.service.PaymentRecordService.PaidOrder;
import com.trupass.core.domain.payment.service.PaymentRecordService.Totals;
import com.trupass.core.domain.reconciliation.entity.OrderAmounts;
import com.trupass.core.domain.reconciliation.service.PaymentReconciliationStore.Open;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 결제 대사. 결제사에 남은 결제 · 취소와 우리 원장의 사용자 결제 · 환불을 맞춰 본다. 응답을 잃어 적지 못한 결제, 두 번 된 결제, 결제사 화면에서 한 취소처럼 주문
 * 진행 중에는 드러나지 않는 어긋남을 찾는다.
 *
 * <ol>
 *   <li>하루(한국 시간)에 결제사 거래가 있었던 주문과 원장에 결제 · 환불이 적힌 주문을 모은다. 어느 한쪽에만 있어도 본다.
 *   <li>주문마다 지금까지 낸 돈과 돌려받은 돈의 합을 양쪽에서 읽어 비교한다. 하루치 합이 아니라 누적이라, 자정을 넘긴 기록이나 여러 번 나눈 취소를 다르게 세지
 *       않는다.
 *   <li>다르면 {@code payment_differences}에 적고 오류 로그를 남긴다. 고치지는 않는다(돈이 움직인 기록이라 사람이 확인한다). 뒤에 맞으면 풀린
 *       것으로 적는다.
 * </ol>
 *
 * <p>지난 결제를 조회할 수 없는 결제사(Mock)면 아무것도 하지 않는다. 결제사 호출이 실패하면 그 날을 적지 않고 다음 주기에 다시 본다.
 */
@Component
class PaymentReconciler {
  private static final Logger log = LoggerFactory.getLogger(PaymentReconciler.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  /** 하루가 끝나고 이만큼 지난 뒤에 본다. 자정에 진행하던 주문이 끝나고, 재시도하던 환불도 대부분 끝난 때다. */
  private static final Duration SETTLE_TIME = Duration.ofHours(3);

  /** 며칠 전까지 거슬러 올라가 보지 않은 날을 보는가(서버나 결제사가 멈췄던 경우). */
  private static final int LOOKBACK_DAYS = 7;

  private final PaymentRecordService payments;
  private final LedgerService ledger;
  private final CheckoutOrderService orders;
  private final PaymentReconciliationStore store;
  private final Clock clock;
  private final boolean enabled;
  private final AtomicBoolean running = new AtomicBoolean();

  PaymentReconciler(
      PaymentRecordService payments,
      LedgerService ledger,
      CheckoutOrderService orders,
      PaymentReconciliationStore store,
      Clock clock,
      @Value("${trupass.payment.reconcile-enabled:true}") boolean enabled) {
    this.payments = payments;
    this.ledger = ledger;
    this.orders = orders;
    this.store = store;
    this.clock = clock;
    this.enabled = enabled;
  }

  /** {@code fixedDelay}를 쓰지 않는 까닭은 {@code DocumentMailSender}와 같다. 앞 실행이 남아 있으면 건너뛴다. */
  @Scheduled(
      initialDelayString = "${trupass.payment.reconcile-initial-delay:2m}",
      fixedRateString = "${trupass.payment.reconcile-interval:1h}")
  void run() {
    if (!enabled || !payments.available() || !running.compareAndSet(false, true)) {
      return;
    }
    try {
      reconcile();
    } catch (GeneralException e) {
      log.warn("payment reconciliation stopped, will retry: {}", e.getErrorCode().getCode());
    } finally {
      running.set(false);
    }
  }

  private void reconcile() {
    String provider = payments.provider();
    for (Open open : store.open(provider)) {
      OrderAmounts amounts = amounts(open.checkoutId(), open.paymentIds());
      store.rechecked(open.checkoutId(), amounts);
      if (amounts.matches()) {
        log.info("payment difference resolved: checkout={}", open.checkoutId());
      }
    }
    LocalDate last = LocalDate.ofInstant(clock.instant().minus(SETTLE_TIME), SEOUL).minusDays(1);
    for (LocalDate day : store.pendingDays(provider, last.minusDays(LOOKBACK_DAYS - 1L), last)) {
      check(provider, day);
    }
  }

  private void check(String provider, LocalDate day) {
    Instant from = day.atStartOfDay(SEOUL).toInstant();
    Instant to = day.plusDays(1).atStartOfDay(SEOUL).toInstant();
    List<PaidOrder> paidOrders = payments.between(from, to);
    Map<String, Order> byOrderNo =
        orders
            .byOrderNos(
                paidOrders.stream().map(PaidOrder::orderNo).collect(Collectors.toSet()), provider)
            .stream()
            .collect(Collectors.toMap(Order::orderNo, Function.identity()));

    Set<Long> checkoutIds = new HashSet<>();
    Map<Long, Set<String>> pgPayments = new HashMap<>();
    int unknown = 0;
    for (PaidOrder paid : paidOrders) {
      Order order = byOrderNo.get(paid.orderNo());
      if (order == null) {
        unknown++;
        continue;
      }
      checkoutIds.add(order.checkoutId());
      pgPayments.computeIfAbsent(order.checkoutId(), id -> new TreeSet<>()).add(paid.paymentId());
    }
    orders.byIds(ledger.customerMovedBetween(from, to), provider).stream()
        .map(Order::checkoutId)
        .forEach(checkoutIds::add);

    Map<Long, OrderAmounts> differences = new TreeMap<>();
    for (Long checkoutId : checkoutIds) {
      OrderAmounts amounts = amounts(checkoutId, pgPayments.getOrDefault(checkoutId, Set.of()));
      if (!amounts.matches()) {
        differences.put(checkoutId, amounts);
      }
    }
    store.dayChecked(provider, day, checkoutIds.size(), unknown, differences);
    differences.forEach((checkoutId, a) ->
        log.error(
            "payment difference: checkout={} day={} pg paid={} refunded={},"
                + " ledger paid={} refunded={}",
            checkoutId,
            day,
            a.pgPaid(),
            a.pgRefunded(),
            a.ledgerPaid(),
            a.ledgerRefunded()));
    log.info(
        "payments reconciled: day={} orders={} differences={} unknown={}",
        day,
        checkoutIds.size(),
        differences.size(),
        unknown);
  }

  /** 그 주문의 양쪽 합계. 결제사를 먼저 읽는다. 원장은 결제사 다음에 적히므로, 그 사이에 끝난 결제가 원장에만 없는 것으로 보이지 않는다. */
  private OrderAmounts amounts(Long checkoutId, Collection<String> seenAtPg) {
    TreeSet<String> paymentIds = new TreeSet<>(ledger.customerPaymentIds(checkoutId));
    paymentIds.addAll(seenAtPg);
    long paid = 0;
    long refunded = 0;
    for (String paymentId : paymentIds) {
      Totals totals = payments.totals(paymentId);
      paid += totals.paid();
      refunded += totals.refunded();
    }
    CustomerTotals recorded =
        ledger
            .customerTotals(List.of(checkoutId))
            .getOrDefault(checkoutId, new CustomerTotals(0, null, 0, null));
    return new OrderAmounts(paymentIds, paid, refunded, recorded.paid(), recorded.refunded());
  }
}
