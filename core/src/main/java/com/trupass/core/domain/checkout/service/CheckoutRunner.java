package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutItem;
import com.trupass.core.domain.checkout.entity.CheckoutStep;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.dto.MerchantClientResDTO;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 주문을 진행한다. 단계마다 "시도 기록(트랜잭션) → 판매자 · PG 호출(트랜잭션 밖) → 결과 기록(트랜잭션)"을 한다(규칙 6). 그래서 서버가 어느 순간에 꺼져도
 * DB에 어디까지 했는지 남고, 재개할 때 같은 멱등키로 다시 불러 첫 결과를 받는다.
 *
 * <ol>
 *   <li>앞으로: HOLD × 판매자 → COLLECT × 1 → PAY × 판매자 → CONFIRM × 판매자. 시간 초과 · 상대 서버 오류는 같은 멱등키로 한 번 더
 *       부른다. 그래도 안 되면 "처리됐는지 모르는 실패"로 남긴다.
 *   <li>실패하면 되돌린다(역순). 판매자에게 대금을 보낸 곳은 예약을 확정 · 취소해 돌려받고(판매자 환불 경로가 예약 취소뿐이다), 사용자 결제는 돌려받은 판매자 몫만큼
 *       취소하고, 잡아 둔 자리는 해제한다. 처리됐는지 모르는 단계는 같은 멱등키로 다시 물어 결과를 확인한 뒤 되돌린다.
 *   <li>되돌리기는 한 번 더 시도하고, 그래도 돈이 돌아오지 않은 곳이 있으면 {@code NEEDS_MANUAL_REVIEW}에서 멈춘다. 자리 해제 실패는 돈이 걸리지
 *       않고 판매자가 만료 시각에 풀어 주므로 수동 확인으로 보내지 않는다.
 * </ol>
 *
 * <p>완료된 주문을 사용자가 취소하면({@code CANCELLING}) 판매자 예약을 하나씩 취소하고 판매자가 돌려준 만큼 사용자에게 환불한다.
 *
 * <p>진행은 {@code lease}로 한 실행자만 맡는다. 맡은 실행자가 죽으면 {@link CheckoutResumer}가 이어받는다.
 */
@Component
class CheckoutRunner {
  private static final Logger log = LoggerFactory.getLogger(CheckoutRunner.class);
  private static final String MDC_KEY = "checkout_id";

  /** 같은 멱등키로 다시 부르면 결과를 알 수 있는 실패(상대가 처리했는지 모른다). */
  private static final Set<BaseErrorCode> RETRYABLE =
      Set.of(
          MerchantErrorCode.TIMEOUT,
          MerchantErrorCode.UNAVAILABLE,
          PaymentErrorCode.PG_TIMEOUT,
          PaymentErrorCode.PG_UNAVAILABLE);

  /** 되돌리기 한 가지를 시도하는 횟수(처음 + 재시도 1회). */
  static final int COMPENSATION_ATTEMPTS = 2;

  /**
   * 예약 취소 한 건을 이어 가는 횟수. 상대 서버가 답하지 않으면 {@link CheckoutResumer}가 다음 차례(기본 30초)에 이어 가고, 이만큼 해도 안 되면
   * 수동 확인으로 멈춘다. 예약하는 중과 달리 잡아 둔 자리가 만료될 일이 없어 오래 기다린다.
   */
  static final int CANCEL_RUNS = 20;

  private final CheckoutStore store;
  private final MerchantClient merchantClient;
  private final PaymentChargeService paymentChargeService;
  private final Clock clock;
  private final Duration lease;
  private final SimpleAsyncTaskExecutor executor;

  CheckoutRunner(
      CheckoutStore store,
      MerchantClient merchantClient,
      PaymentChargeService paymentChargeService,
      Clock clock,
      @Value("${trupass.checkout.lease:2m}") Duration lease) {
    this.store = store;
    this.merchantClient = merchantClient;
    this.paymentChargeService = paymentChargeService;
    this.clock = clock;
    this.lease = lease;
    this.executor = new SimpleAsyncTaskExecutor("checkout-");
    this.executor.setVirtualThreads(true);
  }

  /** 뒤에서 {@link #run}을 부른다. 주문을 저장한 트랜잭션이 커밋된 뒤에 부른다. */
  void runInBackground(Long checkoutId) {
    executor.execute(() -> run(checkoutId));
  }

  /**
   * 주문을 끝까지 진행한다(완료 · 되돌림 · 취소 · 수동 확인 필요 중 하나로). 취소하는데 상대 서버가 답하지 않으면 놓고 멈춘다(다음 차례에 이어 간다). 다른
   * 실행자가 맡고 있거나 이미 끝난 주문이면 아무것도 하지 않는다. 예상하지 못한 오류가 나면 진행을 놓고 멈춘다(재개 작업이 다시 이어받는다).
   */
  void run(Long checkoutId) {
    Instant now = clock.instant();
    CheckoutStore.Lease held = store.claim(checkoutId, now, now.plus(lease)).orElse(null);
    if (held == null) {
      return;
    }
    MDC.put(MDC_KEY, String.valueOf(checkoutId));
    try {
      CheckoutStore.Snapshot snapshot = store.load(checkoutId);
      if (snapshot.checkout().getStatus() == CheckoutStatus.CANCELLING) {
        cancel(held, snapshot);
        return;
      }
      if (snapshot.checkout().getStatus() == CheckoutStatus.IN_PROGRESS) {
        String failure = forward(held);
        if (failure == null) {
          CheckoutStatus end = store.finish(held, CheckoutStatus.COMPLETED, clock.instant());
          log.info("checkout finished: checkout={} status={}", checkoutId, end);
          return;
        }
        // 금액 불일치면 forward가 HOLD 성공과 함께 이미 적었다. 같은 값을 다시 적는다.
        store.startCompensation(held, failure, clock.instant());
        log.info("checkout compensating: checkout={} failure={}", checkoutId, failure);
        snapshot = store.load(checkoutId);
      }
      if (snapshot.checkout().getStatus() == CheckoutStatus.COMPENSATING) {
        CheckoutStatus end = store.finish(held, compensate(held, snapshot), clock.instant());
        if (end == CheckoutStatus.NEEDS_MANUAL_REVIEW) {
          log.error("checkout needs manual review: checkout={}", checkoutId);
        } else {
          log.info("checkout compensated: checkout={}", checkoutId);
        }
      }
    } catch (LeaseLostException e) {
      // 잡은 시간이 지나 다른 실행자가 넘겨받았다. 그 실행자가 이어 가므로 기록 · 보상 없이 멈춘다(놓을 lease도 없다).
      log.warn("checkout lease lost, stopping: checkout={}", checkoutId);
    } catch (RuntimeException e) {
      log.error("checkout run stopped unexpectedly: checkout={}", checkoutId, e);
      store.releaseLease(held);
    } finally {
      MDC.remove(MDC_KEY);
    }
  }

  // ---------------------------------------------------------------- 앞으로

  /**
   * 남은 단계를 차례로 진행한다. 실패하면 그 에러 코드, 모두 성공하면 {@code null}. 단계마다 다시 읽는다(PAY · CONFIRM은 앞 단계가 받은 hold
   * id를 쓴다).
   */
  private String forward(CheckoutStore.Lease held) {
    while (true) {
      CheckoutStore.Snapshot snapshot = store.load(held.checkoutId());
      CheckoutStep step =
          snapshot.steps().stream()
              .filter(s -> s.getStatus() != CheckoutStepStatus.SUCCEEDED)
              .findFirst()
              .orElse(null);
      if (step == null) {
        return null;
      }
      if (step.getStatus() == CheckoutStepStatus.FAILED) {
        // 실패를 적은 뒤 되돌리기로 넘어가기 전에 서버가 꺼졌다.
        return step.getErrorCode();
      }
      String failure = execute(held, snapshot, step);
      if (failure != null) {
        return failure;
      }
    }
  }

  /** 단계 하나. 실패하면 에러 코드. */
  private String execute(
      CheckoutStore.Lease held, CheckoutStore.Snapshot snapshot, CheckoutStep step) {
    // 앞선 실행이 이 단계를 불렀지만 결과를 적기 전에 멈췄다. 이번 호출이 우리 쪽 사전 검사(예: 그사이 지운 카드)에서 막혀도 앞선 호출이 처리됐을 수
    // 있으므로, 실패는 결과를 모르는 실패로 적어 되돌리기에서 같은 멱등키로 다시 확인하게 한다.
    boolean resumed = step.getAttempts() > 0;
    store.attempted(held, step.getId(), clock.instant(), clock.instant().plus(lease));
    Outcome<StepResult> outcome =
        callWithRetry(held, again -> forwardCall(snapshot, step, again || resumed));
    if (outcome.failure() != null) {
      boolean unknown = outcome.unknown() || resumed;
      store.failed(held, step.getId(), outcome.failure(), unknown, clock.instant());
      log.info(
          "checkout step failed: step={} merchant={} code={} unknown={}",
          step.getType(),
          step.getMerchantId(),
          outcome.failure(),
          unknown);
      return outcome.failure();
    }
    StepResult result = outcome.value();
    if (result.heldAmount() != null
        && !fits(result.heldAmount(), snapshot.item(step.getItemId()), snapshot.checkout())) {
      // 자리는 잡혔지만 판매자 금액이 주문 금액보다 높거나 통화가 다르다(그사이 값이 바뀌었다). 잡은 자리(hold id)와 되돌리기 전환을 한 번에 적어,
      // 그 사이에 멈춰도 재개가 이 HOLD를 성공으로 보고 결제(COLLECT)로 넘어가지 않게 한다. 잡은 자리는 되돌리기에서 해제한다.
      String failure = CheckoutErrorCode.AMOUNT_MISMATCH.getCode();
      store.succeededThenCompensate(
          held, step.getId(), result.externalId(), failure, clock.instant());
      return failure;
    }
    if (step.getType() == CheckoutStepType.CONFIRM) {
      store.confirmed(held, step.getId(), result.externalId(), result.reference(), clock.instant());
    } else {
      store.succeeded(held, step.getId(), result.externalId(), clock.instant());
    }
    return null;
  }

  /** 판매자가 잡은 금액이 주문 항목의 통화와 같고 금액을 넘지 않는가. */
  private static boolean fits(Money heldAmount, CheckoutItem item, Checkout checkout) {
    return heldAmount.currency().equals(checkout.getCurrency())
        && heldAmount.amount() <= item.getAmount();
  }

  /**
   * 단계 호출 결과.
   *
   * @param externalId 상대가 준 번호(hold id · 결제 키 · 예약 번호).
   * @param heldAmount HOLD일 때 판매자가 잡은 금액. 다른 단계는 {@code null}.
   * @param reference CONFIRM일 때 여행자가 쓰는 예약번호. 따로 없으면 {@code null}.
   */
  private record StepResult(
      String externalId, @Nullable Money heldAmount, @Nullable String reference) {}

  /** 예약에 적을 여행자. 여권번호가 풀린 채로 들어 있어, 판매자를 부르기 직전에만 읽고 어디에도 남기지 않는다. */
  private List<MerchantClientReqDTO.Traveler> travelers(Checkout checkout) {
    return store.travelers(checkout.getId()).stream()
        .map(t ->
            new MerchantClientReqDTO.Traveler(
                t.getFamilyName(),
                t.getGivenName(),
                t.getBirthDate(),
                t.getGender(),
                t.getPassportNumber(),
                t.getPassportExpiresOn(),
                t.getPassportIssuingCountry()))
        .toList();
  }

  /**
   * 단계에 맞는 판매자 · PG 호출.
   *
   * @param again 이 단계를 앞서 불렀을 수 있다(결과를 모른다)
   */
  private StepResult forwardCall(
      CheckoutStore.Snapshot snapshot, CheckoutStep step, boolean again) {
    Checkout checkout = snapshot.checkout();
    IdempotencyKey key = new IdempotencyKey(step.getIdempotencyKey());
    return switch (step.getType()) {
      case HOLD -> {
        CheckoutItem item = snapshot.item(step.getItemId());
        MerchantClientResDTO.Hold hold =
            merchantClient.hold(
                new MerchantClientReqDTO.Hold(
                    item.getMerchantId(),
                    item.getOfferId(),
                    item.getQuantity(),
                    travelers(checkout),
                    key,
                    again));
        yield new StepResult(hold.holdId(), hold.amount(), null);
      }
      case COLLECT ->
          new StepResult(
              paymentChargeService
                  .charge(
                      checkout.getUserId(),
                      checkout.getPaymentMethodId(),
                      checkout.getPublicId(),
                      checkout.getOrderName(),
                      new Money(checkout.getTotalAmount(), checkout.getCurrency()),
                      key)
                  .paymentId(),
              null,
              null);
      case PAY -> {
        String holdId = holdIdOf(snapshot, step.getItemId());
        merchantClient.pay(
            new MerchantClientReqDTO.Pay(
                step.getMerchantId(),
                holdId,
                new Money(step.getAmount(), checkout.getCurrency()),
                travelers(checkout),
                key,
                again));
        yield new StepResult(holdId, null, null);
      }
      case CONFIRM -> {
        MerchantClientResDTO.Booking booking =
            merchantClient.confirm(step.getMerchantId(), holdIdOf(snapshot, step.getItemId()), key);
        yield new StepResult(booking.bookingId(), null, booking.reference());
      }
    };
  }

  private static String holdIdOf(CheckoutStore.Snapshot snapshot, Long itemId) {
    return snapshot.step(CheckoutStepType.HOLD, itemId).getExternalId();
  }

  // ---------------------------------------------------------------- 되돌리기

  /** 성공한(또는 처리됐는지 모르는) 단계를 역순으로 되돌린다. 돈이 돌아오지 않은 곳이 있으면 수동 확인. */
  private CheckoutStatus compensate(CheckoutStore.Lease held, CheckoutStore.Snapshot snapshot) {
    boolean moneyStuck = false;
    long keptByMerchants = 0;
    List<CheckoutItem> reversed = snapshot.items().reversed();

    // 1. 판매자에게 대금을 보낸 곳: 예약을 확정 · 취소해 돌려받는다(CONFIRM · PAY의 역순).
    for (CheckoutItem item : reversed) {
      MerchantRefund refund = refundMerchant(held, snapshot, item);
      if (refund == MerchantRefund.KEPT) {
        moneyStuck = true;
        keptByMerchants += item.getAmount();
      }
    }

    // 2. 사용자 결제: 판매자에게서 돌려받은 몫(과 보내지 않은 몫)만큼 취소한다.
    if (!refundCustomer(held, snapshot, keptByMerchants)) {
      moneyStuck = true;
    }

    // 3. 잡아 둔 자리를 해제한다(HOLD의 역순).
    for (CheckoutItem item : reversed) {
      releaseHold(held, snapshot, item);
    }
    return moneyStuck ? CheckoutStatus.NEEDS_MANUAL_REVIEW : CheckoutStatus.COMPENSATED;
  }

  private enum MerchantRefund {
    /** 대금을 보내지 않았다. */
    NOTHING_PAID,
    /** 돌려받았다. */
    REFUNDED,
    /** 돌려받지 못했다(수동 확인). */
    KEPT
  }

  private MerchantRefund refundMerchant(
      CheckoutStore.Lease held, CheckoutStore.Snapshot snapshot, CheckoutItem item) {
    CheckoutStep pay = snapshot.step(CheckoutStepType.PAY, item.getId());
    CheckoutStep confirm = snapshot.step(CheckoutStepType.CONFIRM, item.getId());
    if (pay.getStatus() == CheckoutStepStatus.COMPENSATION_FAILED
        || confirm.getStatus() == CheckoutStepStatus.COMPENSATION_FAILED) {
      return MerchantRefund.KEPT;
    }
    if (!touched(pay) && !touched(confirm)) {
      // 대금을 보낸 적이 없거나, 앞선 실행에서 이미 돌려받았다(재개).
      return confirm.getStatus() == CheckoutStepStatus.COMPENSATED
          ? MerchantRefund.REFUNDED
          : MerchantRefund.NOTHING_PAID;
    }
    String holdId = holdIdOf(snapshot, item.getId());
    boolean confirmed = confirm.getStatus() == CheckoutStepStatus.SUCCEEDED;
    CheckoutStep target = confirmed ? confirm : pay;
    // 한 번 얻은 예약 번호는 다시 묻지 않는다. 취소 응답을 잃은 뒤에 확정을 다시 부르면 이미 취소된 예약이라 거절될 수 있다.
    String bookingId = confirmed ? confirm.getExternalId() : null;
    for (int attempt = 0; attempt < COMPENSATION_ATTEMPTS; attempt++) {
      store.compensationAttempted(
          held, target.getId(), clock.instant(), clock.instant().plus(lease));
      try {
        if (bookingId == null) {
          // 대금을 보냈는지 모르거나 보냈지만 확정하지 못했다. 같은 멱등키로 확정을 다시 불러 예약 번호를 얻는다.
          try {
            bookingId =
                merchantClient
                    .confirm(
                        item.getMerchantId(),
                        holdId,
                        new IdempotencyKey(confirm.getIdempotencyKey()))
                    .bookingId();
          } catch (GeneralException e) {
            if (e.getErrorCode() == MerchantErrorCode.REJECTED
                && pay.getStatus() != CheckoutStepStatus.SUCCEEDED) {
              // 확정할 수 없는 hold다(대금이 가지 않았다). 자리 해제만 하면 된다.
              store.compensated(held, pay.getId(), clock.instant());
              return MerchantRefund.NOTHING_PAID;
            }
            throw e;
          }
        }
        store.requireOwner(held);
        MerchantClientResDTO.Cancellation cancellation =
            merchantClient.cancel(
                item.getMerchantId(),
                bookingId,
                IdempotencyKey.of(
                    snapshot.checkout().getPublicId(), item.getMerchantId(), "CANCEL"));
        store.merchantRefunded(
            held,
            item,
            List.of(
                pay.getId(),
                confirm.getId(),
                snapshot.step(CheckoutStepType.HOLD, item.getId()).getId()),
            bookingId,
            cancellation.refundedAmount(),
            clock.instant());
        return MerchantRefund.REFUNDED;
      } catch (GeneralException e) {
        log.warn(
            "merchant refund failed: merchant={} attempt={} code={}",
            item.getMerchantId(),
            attempt + 1,
            e.getErrorCode().getCode());
        if (attempt == COMPENSATION_ATTEMPTS - 1) {
          store.compensationFailed(
              held, target.getId(), e.getErrorCode().getCode(), clock.instant());
          return MerchantRefund.KEPT;
        }
      }
    }
    return MerchantRefund.KEPT;
  }

  /** 사용자 결제를 되돌린다. 돈이 모두 정리됐으면 true. */
  private boolean refundCustomer(
      CheckoutStore.Lease held, CheckoutStore.Snapshot snapshot, long keptByMerchants) {
    Checkout checkout = snapshot.checkout();
    CheckoutStep collect = snapshot.step(CheckoutStepType.COLLECT, null);
    if (collect.getStatus() == CheckoutStepStatus.COMPENSATED) {
      return keptByMerchants == 0;
    }
    if (collect.getStatus() == CheckoutStepStatus.COMPENSATION_FAILED) {
      return false;
    }
    if (!touched(collect)) {
      return keptByMerchants == 0;
    }
    long refundable = checkout.getTotalAmount() - keptByMerchants;
    for (int attempt = 0; attempt < COMPENSATION_ATTEMPTS; attempt++) {
      store.compensationAttempted(
          held, collect.getId(), clock.instant(), clock.instant().plus(lease));
      try {
        String paymentId = collect.getExternalId();
        if (collect.getStatus() != CheckoutStepStatus.SUCCEEDED) {
          // 결제됐는지 모른다. 같은 멱등키로 다시 불러 PG가 가진 첫 결과를 받는다.
          paymentId =
              paymentChargeService
                  .charge(
                      checkout.getUserId(),
                      checkout.getPaymentMethodId(),
                      checkout.getPublicId(),
                      checkout.getOrderName(),
                      new Money(checkout.getTotalAmount(), checkout.getCurrency()),
                      new IdempotencyKey(collect.getIdempotencyKey()))
                  .paymentId();
          store.succeeded(held, collect.getId(), paymentId, clock.instant());
        }
        if (refundable > 0) {
          store.requireOwner(held);
          PaymentChargeService.Cancelled cancelled =
              paymentChargeService.cancel(
                  paymentId,
                  refundable == checkout.getTotalAmount()
                      ? null
                      : new Money(refundable, checkout.getCurrency()),
                  "주문 되돌리기",
                  IdempotencyKey.of(checkout.getPublicId(), IdempotencyKey.PLATFORM, "REFUND"));
          store.customerRefunded(
              held, collect.getId(), paymentId, cancelled.remaining(), clock.instant());
        } else {
          store.compensated(held, collect.getId(), clock.instant());
        }
        return keptByMerchants == 0;
      } catch (GeneralException e) {
        if (e.getErrorCode() == PaymentErrorCode.PAYMENT_REJECTED) {
          // 다시 물었더니 결제가 승인되지 않았다(돈이 나가지 않았다).
          store.compensated(held, collect.getId(), clock.instant());
          return keptByMerchants == 0;
        }
        log.warn(
            "customer refund failed: attempt={} code={}", attempt + 1, e.getErrorCode().getCode());
        if (attempt == COMPENSATION_ATTEMPTS - 1) {
          store.compensationFailed(
              held, collect.getId(), e.getErrorCode().getCode(), clock.instant());
          return false;
        }
      }
    }
    return false;
  }

  /** 잡아 둔 자리를 놓는다. 실패해도 돈이 걸리지 않고 판매자가 만료 시각에 풀어 주므로 기록만 한다. */
  private void releaseHold(
      CheckoutStore.Lease held, CheckoutStore.Snapshot snapshot, CheckoutItem item) {
    CheckoutStep hold = snapshot.step(CheckoutStepType.HOLD, item.getId());
    CheckoutStep pay = snapshot.step(CheckoutStepType.PAY, item.getId());
    if (!touched(hold)
        || touched(pay)
        || hold.getStatus() == CheckoutStepStatus.COMPENSATION_FAILED) {
      return;
    }
    IdempotencyKey releaseKey =
        IdempotencyKey.of(snapshot.checkout().getPublicId(), item.getMerchantId(), "RELEASE");
    for (int attempt = 0; attempt < COMPENSATION_ATTEMPTS; attempt++) {
      store.compensationAttempted(held, hold.getId(), clock.instant(), clock.instant().plus(lease));
      try {
        String holdId = hold.getExternalId();
        if (hold.getStatus() != CheckoutStepStatus.SUCCEEDED) {
          // 자리를 잡았는지 모른다. 같은 멱등키로 다시 물어 hold id를 얻는다.
          holdId =
              merchantClient
                  .hold(
                      new MerchantClientReqDTO.Hold(
                          item.getMerchantId(),
                          item.getOfferId(),
                          item.getQuantity(),
                          travelers(snapshot.checkout()),
                          new IdempotencyKey(hold.getIdempotencyKey()),
                          true))
                  .holdId();
          store.succeeded(held, hold.getId(), holdId, clock.instant());
        }
        store.requireOwner(held);
        merchantClient.release(item.getMerchantId(), holdId, releaseKey);
        store.compensated(held, hold.getId(), clock.instant());
        return;
      } catch (GeneralException e) {
        if (e.getErrorCode() == MerchantErrorCode.SOLD_OUT
            || e.getErrorCode() == MerchantErrorCode.OFFER_NOT_FOUND) {
          // 다시 물었더니 자리를 잡지 못한 것이었다.
          store.compensated(held, hold.getId(), clock.instant());
          return;
        }
        if (attempt == COMPENSATION_ATTEMPTS - 1) {
          log.warn(
              "hold release failed, leaving it to expire: merchant={} code={}",
              item.getMerchantId(),
              e.getErrorCode().getCode());
          store.compensationFailed(held, hold.getId(), e.getErrorCode().getCode(), clock.instant());
        }
      }
    }
  }

  /** 성공했거나, 처리됐는지 모르게 실패한 단계(되돌릴 대상일 수 있다). */
  private static boolean touched(CheckoutStep step) {
    return step.getStatus() == CheckoutStepStatus.SUCCEEDED
        || (step.getStatus() == CheckoutStepStatus.FAILED && step.isOutcomeUnknown());
  }

  // ---------------------------------------------------------------- 사용자의 예약 취소

  /**
   * 판매자 예약을 차례로 취소하고, 판매자가 돌려준 만큼 사용자에게 환불한다. 환불은 모든 예약의 결과가 정해진 뒤 한 번만 한다.
   *
   * <ul>
   *   <li>첫 예약부터 거절되면 바뀐 것이 없으므로 완료 상태로 돌아간다. 항공이 먼저라, 거절이 잦은 항공이 막히면 숙소는 건드리지 않는다.
   *   <li>상대가 취소했는지 모르면 놓고 멈춘다. 다음 차례에 같은 멱등키로 다시 불러 결과를 받는다.
   *   <li>일부만 취소됐으면 취소된 몫은 환불하고 수동 확인으로 닫는다.
   * </ul>
   */
  private void cancel(CheckoutStore.Lease held, CheckoutStore.Snapshot snapshot) {
    Checkout checkout = snapshot.checkout();
    boolean last = store.cancellationAttempted(held, clock.instant()) >= CANCEL_RUNS;
    String merchantStep = "CANCEL_" + checkout.getCancelRequestCount();
    boolean unresolved = false;
    for (CheckoutItem item : snapshot.items()) {
      if (item.isCancelled()) {
        continue;
      }
      String bookingId = snapshot.step(CheckoutStepType.CONFIRM, item.getId()).getExternalId();
      store.extendLease(held, clock.instant().plus(lease));
      Outcome<MerchantClientResDTO.Cancellation> outcome =
          callWithRetry(
              held,
              again ->
                  merchantClient.cancel(
                      item.getMerchantId(),
                      bookingId,
                      IdempotencyKey.of(
                          checkout.getPublicId(), item.getMerchantId(), merchantStep)));
      if (outcome.failure() == null) {
        store.itemCancelled(
            held, item.getId(), bookingId, outcome.value().refundedAmount(), clock.instant());
        continue;
      }
      log.warn(
          "booking cancellation failed: merchant={} code={} unknown={}",
          item.getMerchantId(),
          outcome.failure(),
          outcome.unknown());
      if (!outcome.unknown()
          && store.rejectCancellation(held, outcome.failure(), clock.instant())) {
        log.info("cancellation rejected, booking kept: checkout={}", checkout.getId());
        return;
      }
      store.itemCancelFailed(held, item.getId(), outcome.failure());
      unresolved |= outcome.unknown();
    }
    if (unresolved && !last) {
      store.releaseLease(held);
      return;
    }

    Outcome<Long> refund = refundCancelled(held, store.load(checkout.getId()));
    if (refund.unknown() && !last) {
      store.releaseLease(held);
      return;
    }
    CheckoutStatus end = store.finishCancellation(held, refund.failure(), clock.instant());
    if (end == CheckoutStatus.CANCELLED) {
      log.info("checkout cancelled: checkout={}", checkout.getId());
    } else {
      log.error("cancellation needs manual review: checkout={}", checkout.getId());
    }
  }

  /** 취소된 예약에서 돌려받은 돈을 사용자에게 돌려준다. 이미 돌려줬으면 아무것도 하지 않는다. */
  private Outcome<Long> refundCancelled(CheckoutStore.Lease held, CheckoutStore.Snapshot snapshot) {
    Checkout checkout = snapshot.checkout();
    if (checkout.getRefundedAmount() != null) {
      return new Outcome<>(checkout.getRefundedAmount(), null, false);
    }
    long amount =
        snapshot.items().stream()
            .filter(CheckoutItem::isCancelled)
            .mapToLong(CheckoutItem::getRefundedAmount)
            .sum();
    if (amount == 0) {
      store.customerRefundedByCancellation(held, null, 0, clock.instant());
      return new Outcome<>(0L, null, false);
    }
    String paymentId = snapshot.step(CheckoutStepType.COLLECT, null).getExternalId();
    store.extendLease(held, clock.instant().plus(lease));
    Outcome<Long> outcome =
        callWithRetry(
            held,
            again ->
                paymentChargeService
                    .cancel(
                        paymentId,
                        amount == checkout.getTotalAmount()
                            ? null
                            : new Money(amount, checkout.getCurrency()),
                        "예약 취소",
                        IdempotencyKey.of(
                            checkout.getPublicId(), IdempotencyKey.PLATFORM, "CANCEL_REFUND"))
                    .cancelled()
                    .amount());
    if (outcome.failure() == null) {
      store.customerRefundedByCancellation(held, paymentId, outcome.value(), clock.instant());
    } else {
      log.error(
          "customer refund failed after cancellation: checkout={} code={} unknown={}",
          checkout.getId(),
          outcome.failure(),
          outcome.unknown());
    }
    return outcome;
  }

  // ---------------------------------------------------------------- 호출 도우미

  /** 성공 값 또는 실패 코드. {@code unknown}이면 상대가 처리했는지 모른다. */
  private record Outcome<T>(T value, String failure, boolean unknown) {}

  /** 상대 호출. {@code again}은 같은 호출을 앞서 보냈는데 결과를 모르는지다. */
  @FunctionalInterface
  private interface Call<T> {
    T run(boolean again);
  }

  /**
   * 부른다. 결과를 모르는 실패면 같은 멱등키로 한 번 더 부른다. 다시 부르기 전에 아직 이 실행자가 맡고 있는지 본다(그사이 넘겨받혔으면 {@link
   * LeaseLostException}으로 멈춘다).
   *
   * <p>앞선 호출의 결과를 모르면, 다시 부른 호출이 우리 쪽 사전 검사(예: 그사이 지운 카드)에서 막혀도 실패는 결과를 모르는 실패로 남긴다. 앞선 호출이 처리됐을 수
   * 있기 때문이다.
   */
  private <T> Outcome<T> callWithRetry(CheckoutStore.Lease held, Call<T> call) {
    boolean earlierUnknown = false;
    for (int attempt = 0; ; attempt++) {
      if (attempt > 0) {
        store.requireOwner(held);
      }
      try {
        return new Outcome<>(call.run(earlierUnknown), null, false);
      } catch (GeneralException e) {
        boolean retryable = RETRYABLE.contains(e.getErrorCode());
        if (retryable && attempt == 0) {
          earlierUnknown = true;
          continue;
        }
        return new Outcome<>(null, e.getErrorCode().getCode(), retryable || earlierUnknown);
      } catch (RuntimeException e) {
        log.warn("checkout step call failed unexpectedly", e);
        return new Outcome<>(null, CheckoutErrorCode.NEEDS_MANUAL_REVIEW.getCode(), true);
      }
    }
  }
}
