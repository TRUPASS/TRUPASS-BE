package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutItem;
import com.trupass.core.domain.checkout.entity.CheckoutStep;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.repository.CheckoutItemRepository;
import com.trupass.core.domain.checkout.repository.CheckoutRepository;
import com.trupass.core.domain.checkout.repository.CheckoutStepRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문 저장과 상태 바꾸기. 짧은 트랜잭션만 열고 외부 호출은 하지 않는다(규칙 6). 판매자 · PG 호출은 {@link CheckoutRunner}가 이 메서드들 사이에서
 * 트랜잭션 밖에서 한다.
 */
@Component
class CheckoutStore {
  static final Set<CheckoutStatus> RUNNING =
      EnumSet.of(CheckoutStatus.IN_PROGRESS, CheckoutStatus.COMPENSATING);

  /** 주문 한 건과 딸린 항목 · 단계. */
  record Snapshot(Checkout checkout, List<CheckoutItem> items, List<CheckoutStep> steps) {

    CheckoutItem item(Long itemId) {
      return items.stream().filter(i -> i.getId().equals(itemId)).findFirst().orElseThrow();
    }

    /** 그 항목의 그 단계(COLLECT는 항목 없이 하나). */
    CheckoutStep step(CheckoutStepType type, Long itemId) {
      return steps.stream()
          .filter(s -> s.getType() == type)
          .filter(s -> itemId == null || itemId.equals(s.getItemId()))
          .findFirst()
          .orElseThrow();
    }
  }

  private final CheckoutRepository checkoutRepository;
  private final CheckoutItemRepository itemRepository;
  private final CheckoutStepRepository stepRepository;

  CheckoutStore(
      CheckoutRepository checkoutRepository,
      CheckoutItemRepository itemRepository,
      CheckoutStepRepository stepRepository) {
    this.checkoutRepository = checkoutRepository;
    this.itemRepository = itemRepository;
    this.stepRepository = stepRepository;
  }

  /**
   * 주문과 항목, 모든 단계를 PENDING으로 만든다: HOLD × 항목 → COLLECT × 1 → PAY × 항목 → CONFIRM × 항목. 멱등키는 여기서 정하고
   * 바꾸지 않는다. 같은 사람의 주문이 이미 진행 중이면 DB 제약에 걸린다(부르는 쪽이 {@code CHECKOUT409_3}으로 바꾼다).
   */
  @Transactional
  Snapshot create(CheckoutService.StartCommand command, String publicId, Instant now) {
    long total = command.items().stream().mapToLong(CheckoutService.StartItem::amount).sum();
    Checkout checkout =
        checkoutRepository.saveAndFlush(
            new Checkout(
                publicId,
                command.userId(),
                command.paymentMethodId(),
                command.orderName(),
                total,
                command.currency(),
                now));
    List<CheckoutItem> items = new ArrayList<>();
    int itemSeq = 0;
    for (CheckoutService.StartItem item : command.items()) {
      items.add(
          new CheckoutItem(
              checkout.getId(),
              ++itemSeq,
              item.merchantId(),
              item.offerId(),
              item.category(),
              item.title(),
              item.quantity(),
              item.amount()));
    }
    items = itemRepository.saveAll(items);

    List<CheckoutStep> steps = new ArrayList<>();
    int seq = 0;
    for (CheckoutItem item : items) {
      steps.add(step(checkout, ++seq, CheckoutStepType.HOLD, item, now));
    }
    steps.add(
        new CheckoutStep(
            checkout.getId(),
            ++seq,
            CheckoutStepType.COLLECT,
            null,
            IdempotencyKey.PLATFORM,
            IdempotencyKey.of(publicId, IdempotencyKey.PLATFORM, CheckoutStepType.COLLECT.name())
                .value(),
            total,
            now));
    for (CheckoutItem item : items) {
      steps.add(step(checkout, ++seq, CheckoutStepType.PAY, item, now));
    }
    for (CheckoutItem item : items) {
      steps.add(step(checkout, ++seq, CheckoutStepType.CONFIRM, item, now));
    }
    steps = stepRepository.saveAll(steps);
    return new Snapshot(checkout, items, steps);
  }

  private static CheckoutStep step(
      Checkout checkout, int seq, CheckoutStepType type, CheckoutItem item, Instant now) {
    return new CheckoutStep(
        checkout.getId(),
        seq,
        type,
        item.getId(),
        item.getMerchantId(),
        IdempotencyKey.of(checkout.getPublicId(), item.getMerchantId(), type.name()).value(),
        item.getAmount(),
        now);
  }

  /** 진행을 맡는다. 다른 실행자가 잡고 있거나 끝난 주문이면 false. */
  @Transactional
  boolean claim(Long checkoutId, Instant now, Instant leaseUntil) {
    return checkoutRepository.claim(checkoutId, RUNNING, now, leaseUntil) == 1;
  }

  @Transactional
  void releaseLease(Long checkoutId) {
    checkoutRepository.releaseLease(checkoutId);
  }

  @Transactional(readOnly = true)
  Snapshot load(Long checkoutId) {
    Checkout checkout =
        checkoutRepository
            .findById(checkoutId)
            .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
    return snapshot(checkout);
  }

  @Transactional(readOnly = true)
  Optional<Snapshot> loadOwned(Long userId, Long checkoutId) {
    return checkoutRepository.findByIdAndUserId(checkoutId, userId).map(this::snapshot);
  }

  private Snapshot snapshot(Checkout checkout) {
    return new Snapshot(
        checkout,
        itemRepository.findByCheckoutIdOrderBySeqAsc(checkout.getId()),
        stepRepository.findByCheckoutIdOrderBySeqAsc(checkout.getId()));
  }

  /** 단계를 부르기 직전. 시도 수를 세고 진행을 늘린다. */
  @Transactional
  void attempted(Long stepId, Instant now, Instant leaseUntil) {
    CheckoutStep step = stepRepository.findById(stepId).orElseThrow();
    step.attempted(now);
    checkoutRepository.extendLease(step.getCheckoutId(), leaseUntil);
  }

  @Transactional
  void succeeded(Long stepId, String externalId, Instant now) {
    stepRepository.findById(stepId).orElseThrow().succeeded(externalId, now);
  }

  @Transactional
  void failed(Long stepId, String errorCode, boolean outcomeUnknown, Instant now) {
    stepRepository.findById(stepId).orElseThrow().failed(errorCode, outcomeUnknown, now);
  }

  @Transactional
  void startCompensation(Long checkoutId, String failureCode, Instant now) {
    checkoutRepository.findById(checkoutId).orElseThrow().startCompensation(failureCode, now);
  }

  /** 되돌리기를 부르기 직전. */
  @Transactional
  void compensationAttempted(Long stepId, Instant now, Instant leaseUntil) {
    CheckoutStep step = stepRepository.findById(stepId).orElseThrow();
    step.compensationAttempted(now);
    checkoutRepository.extendLease(step.getCheckoutId(), leaseUntil);
  }

  @Transactional
  void compensated(Long stepId, Instant now) {
    stepRepository.findById(stepId).orElseThrow().compensated(now);
  }

  @Transactional
  void compensationFailed(Long stepId, String errorCode, Instant now) {
    stepRepository.findById(stepId).orElseThrow().compensationFailed(errorCode, now);
  }

  @Transactional
  void finish(Long checkoutId, CheckoutStatus status, Instant now) {
    checkoutRepository.findById(checkoutId).orElseThrow().finish(status, now);
  }

  @Transactional(readOnly = true)
  List<Long> resumable(Instant now) {
    return checkoutRepository.findResumable(RUNNING, now);
  }
}
