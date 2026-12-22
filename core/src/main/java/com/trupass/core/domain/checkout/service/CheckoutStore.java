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
import java.util.UUID;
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

  /**
   * 진행을 맡은 실행자 한 명의 lease. 상태를 기록하는 메서드는 모두 이것을 받아, 주문 행을 잠근 뒤 {@code token}이 지금 맡은 실행자의 것인지
   * 확인한다(펜싱). 다르면 {@link LeaseLostException}을 던진다.
   */
  record Lease(Long checkoutId, String token) {}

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

  /** 진행을 맡는다. 다른 실행자가 잡고 있거나 끝난 주문이면 비어 있다. 맡으면 새 토큰을 남긴다. */
  @Transactional
  Optional<Lease> claim(Long checkoutId, Instant now, Instant leaseUntil) {
    String token = UUID.randomUUID().toString();
    return checkoutRepository.claim(checkoutId, RUNNING, now, leaseUntil, token) == 1
        ? Optional.of(new Lease(checkoutId, token))
        : Optional.empty();
  }

  /** 진행을 놓는다. 이미 넘겨받혔으면 아무것도 하지 않는다(놓을 것이 없다). */
  @Transactional
  void releaseLease(Lease lease) {
    checkoutRepository.releaseLease(lease.checkoutId(), lease.token());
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

  /**
   * 단계를 부르기 직전. 시도 수를 세고 진행을 늘린다. 외부 호출은 늘 이 기록(또는 {@link #compensationAttempted}) 뒤에 하므로, lease를
   * 잃은 실행자는 판매자 · PG를 새로 부르지 못한다.
   */
  @Transactional
  void attempted(Lease lease, Long stepId, Instant now, Instant leaseUntil) {
    CheckoutStep step = fencedStep(lease, stepId);
    step.attempted(now);
    checkoutRepository.extendLease(lease.checkoutId(), lease.token(), leaseUntil);
  }

  @Transactional
  void succeeded(Lease lease, Long stepId, String externalId, Instant now) {
    fencedStep(lease, stepId).succeeded(externalId, now);
  }

  @Transactional
  void failed(Lease lease, Long stepId, String errorCode, boolean outcomeUnknown, Instant now) {
    fencedStep(lease, stepId).failed(errorCode, outcomeUnknown, now);
  }

  /** 단계 성공(상대가 준 번호)과 되돌리기 전환을 한 트랜잭션에 적는다. 성공했지만 결과를 받아들일 수 없을 때(HOLD 금액 불일치). */
  @Transactional
  void succeededThenCompensate(
      Lease lease, Long stepId, String externalId, String failureCode, Instant now) {
    fencedStep(lease, stepId).succeeded(externalId, now);
    fence(lease).startCompensation(failureCode, now);
  }

  @Transactional
  void startCompensation(Lease lease, String failureCode, Instant now) {
    fence(lease).startCompensation(failureCode, now);
  }

  /** 되돌리기를 부르기 직전. */
  @Transactional
  void compensationAttempted(Lease lease, Long stepId, Instant now, Instant leaseUntil) {
    CheckoutStep step = fencedStep(lease, stepId);
    step.compensationAttempted(now);
    checkoutRepository.extendLease(lease.checkoutId(), lease.token(), leaseUntil);
  }

  @Transactional
  void compensated(Lease lease, Long stepId, Instant now) {
    fencedStep(lease, stepId).compensated(now);
  }

  @Transactional
  void compensationFailed(Lease lease, Long stepId, String errorCode, Instant now) {
    fencedStep(lease, stepId).compensationFailed(errorCode, now);
  }

  /**
   * 아직 이 실행자가 맡고 있는지 본다. 기록 없이 외부 호출을 이어서 할 때(재시도, 확정 뒤 취소) 그 직전에 부른다. 확인과 호출 사이에 넘겨받힐 수는 있으므로, 그
   * 경우의 중복 호출은 상대의 멱등 처리에 맡긴다.
   *
   * @throws LeaseLostException 넘겨받혔으면
   */
  @Transactional
  void requireOwner(Lease lease) {
    fence(lease);
  }

  /** 끝낸다. 잡고 있던 진행(토큰 포함)도 놓는다. */
  @Transactional
  void finish(Lease lease, CheckoutStatus status, Instant now) {
    fence(lease).finish(status, now);
  }

  /**
   * 주문 행을 잠그고 토큰을 확인한다. 잠근 동안 다른 실행자는 넘겨받지 못하므로, 확인을 통과하면 이 트랜잭션의 기록이 끝날 때까지 이 실행자가 맡은 채다.
   *
   * @throws LeaseLostException 다른 실행자가 넘겨받았거나 이미 끝난 주문이라 토큰이 다르면
   */
  private Checkout fence(Lease lease) {
    Checkout checkout =
        checkoutRepository
            .findByIdForUpdate(lease.checkoutId())
            .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
    if (!lease.token().equals(checkout.getLeaseOwner())) {
      throw new LeaseLostException(lease.checkoutId());
    }
    return checkout;
  }

  private CheckoutStep fencedStep(Lease lease, Long stepId) {
    fence(lease);
    CheckoutStep step = stepRepository.findById(stepId).orElseThrow();
    if (!step.getCheckoutId().equals(lease.checkoutId())) {
      throw new IllegalArgumentException("step " + stepId + " is not in " + lease.checkoutId());
    }
    return step;
  }

  @Transactional(readOnly = true)
  List<Long> resumable(Instant now) {
    return checkoutRepository.findResumable(RUNNING, now);
  }
}
