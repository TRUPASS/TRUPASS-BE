package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.entity.CheckoutStep;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * 주문을 만들고 진행을 뒤에서 시작한다. 진행은 {@link CheckoutRunner}가 하고, 서버가 중간에 꺼지면 {@link CheckoutResumer}가 이어 간다.
 *
 * <p>이 클래스는 트랜잭션을 열지 않는다. 주문 저장은 {@link CheckoutStore}의 짧은 트랜잭션이고, 진행(외부 호출)은 저장이 커밋된 뒤 다른 스레드에서
 * 한다.
 */
@Service
public class CheckoutService {
  private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);
  static final int MAX_ITEMS = 5;
  private static final String RUNNING_CONSTRAINT = "uk_checkouts_user_running";

  /**
   * 주문 항목 하나(판매자마다 하나).
   *
   * @param amount 이 항목의 금액(통화 최소 단위). 서버가 확정한 금액만 넘긴다.
   */
  public record StartItem(
      String merchantId,
      String offerId,
      OfferCategory category,
      String title,
      int quantity,
      long amount) {}

  /** 주문 만들기. 결제 권한 검증과 조합 → 항목 변환은 2단계에서 이 앞에 붙는다. */
  public record StartCommand(
      Long userId,
      Long paymentMethodId,
      String orderName,
      String currency,
      List<StartItem> items) {}

  /** 주문 진행 상태. */
  public record CheckoutView(
      Long checkoutId,
      String status,
      long totalAmount,
      String currency,
      String failureCode,
      List<StepView> steps,
      Instant createdAt,
      Instant finishedAt) {}

  /** 단계 하나. {@code merchantId}가 {@code trupass}면 사용자 결제(COLLECT)다. */
  public record StepView(String type, String merchantId, String status, String errorCode) {}

  private final CheckoutStore store;
  private final CheckoutRunner runner;
  private final PaymentChargeService paymentChargeService;
  private final Clock clock;
  private final SimpleAsyncTaskExecutor executor;

  public CheckoutService(
      CheckoutStore store,
      CheckoutRunner runner,
      PaymentChargeService paymentChargeService,
      Clock clock) {
    this.store = store;
    this.runner = runner;
    this.paymentChargeService = paymentChargeService;
    this.clock = clock;
    this.executor = new SimpleAsyncTaskExecutor("checkout-");
    this.executor.setVirtualThreads(true);
  }

  /**
   * 주문을 만들고 진행을 뒤에서 시작한다. 바로 돌려주는 상태는 {@code IN_PROGRESS}다.
   *
   * <ul>
   *   <li>항목이 비었거나 5개를 넘거나 판매자가 겹치거나 금액이 0 이하면 {@code CHECKOUT400_1}.
   *   <li>내 ACTIVE 결제수단이 아니면 {@code PAYMENT404_2}.
   *   <li>진행 중인 주문이 있으면 {@code CHECKOUT409_3}.
   *   <li>설정된 결제사가 결제 취소를 못 하면(토스, 3단계 전) {@code CHECKOUT503_1}. 실패했을 때 사용자 결제를 되돌릴 수 없는 주문을 만들지
   *       않는다.
   * </ul>
   */
  public CheckoutView start(StartCommand command) {
    validate(command);
    if (!paymentChargeService.supportsCancel()) {
      throw new GeneralException(CheckoutErrorCode.PAYMENT_CANCEL_UNSUPPORTED);
    }
    paymentChargeService.requireUsable(command.userId(), command.paymentMethodId());
    CheckoutStore.Snapshot created;
    try {
      created = store.create(command, newPublicId(), clock.instant());
    } catch (DataIntegrityViolationException e) {
      if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(RUNNING_CONSTRAINT)) {
        throw new GeneralException(CheckoutErrorCode.ALREADY_RUNNING, e);
      }
      throw e;
    }
    Long checkoutId = created.checkout().getId();
    executor.execute(() -> runner.run(checkoutId));
    log.info("checkout started: checkout={} items={}", checkoutId, created.items().size());
    return view(created);
  }

  /** 내 주문의 진행 상태. 남의 주문이면 없는 주문과 같이 {@code CHECKOUT404_1}. */
  public CheckoutView get(Long userId, Long checkoutId) {
    return store
        .loadOwned(userId, checkoutId)
        .map(CheckoutService::view)
        .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
  }

  private static void validate(StartCommand command) {
    List<StartItem> items = command.items();
    if (items == null || items.isEmpty() || items.size() > MAX_ITEMS) {
      throw new GeneralException(CheckoutErrorCode.INVALID_ITEMS);
    }
    Set<String> merchants = new HashSet<>();
    for (StartItem item : items) {
      if (item.merchantId() == null
          || !merchants.add(item.merchantId())
          || item.offerId() == null
          || item.amount() <= 0
          || item.quantity() <= 0) {
        throw new GeneralException(CheckoutErrorCode.INVALID_ITEMS);
      }
    }
    // 통화 형식은 Money가 확인한다.
    new Money(0, command.currency());
  }

  private static String newPublicId() {
    return "co_" + UUID.randomUUID().toString().replace("-", "");
  }

  static CheckoutView view(CheckoutStore.Snapshot snapshot) {
    var checkout = snapshot.checkout();
    return new CheckoutView(
        checkout.getId(),
        checkout.getStatus().name(),
        checkout.getTotalAmount(),
        checkout.getCurrency(),
        checkout.getFailureCode(),
        snapshot.steps().stream().map(CheckoutService::stepView).toList(),
        checkout.getCreatedAt(),
        checkout.getFinishedAt());
  }

  private static StepView stepView(CheckoutStep step) {
    String error =
        step.getCompensationError() != null ? step.getCompensationError() : step.getErrorCode();
    return new StepView(
        step.getType().name(), step.getMerchantId(), step.getStatus().name(), error);
  }
}
