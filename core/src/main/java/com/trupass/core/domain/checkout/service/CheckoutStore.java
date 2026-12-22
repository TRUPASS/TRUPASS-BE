package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutItem;
import com.trupass.core.domain.checkout.entity.CheckoutStep;
import com.trupass.core.domain.checkout.entity.CheckoutTraveler;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.repository.CheckoutItemRepository;
import com.trupass.core.domain.checkout.repository.CheckoutRepository;
import com.trupass.core.domain.checkout.repository.CheckoutStepRepository;
import com.trupass.core.domain.checkout.repository.CheckoutTravelerRepository;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.domain.traveler.service.TravelerSnapshot;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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

  /** 결제 권한 월 한도에 세는 상태: 승인한 뒤 돈이 나갔거나 나갈 수 있는 주문. 되돌려 끝난 주문과 초안은 세지 않는다. */
  static final Set<CheckoutStatus> COUNTED_FOR_LIMIT =
      EnumSet.of(
          CheckoutStatus.IN_PROGRESS,
          CheckoutStatus.COMPENSATING,
          CheckoutStatus.COMPLETED,
          CheckoutStatus.NEEDS_MANUAL_REVIEW);

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  /** 초안 항목 하나. {@code amount}는 판매자 견적, {@code searchedAmount}는 검색에서 본 금액. */
  record DraftItem(
      String merchantId,
      String offerId,
      OfferCategory category,
      String title,
      long amount,
      long searchedAmount) {}

  /** 새 초안. */
  record NewDraft(
      Long userId,
      Long paymentMethodId,
      Long mandateId,
      Long searchId,
      int searchVersionNo,
      String orderName,
      String currency,
      Instant expiresAt,
      List<DraftItem> items,
      List<TravelerSnapshot> travelers) {}

  /** 승인 직전 확인. 주문 행을 잠근 트랜잭션 안에서, 이번 달 사용액(이 주문 빼고)과 함께 부른다. 막으려면 던진다. */
  @FunctionalInterface
  interface ApprovalCheck {
    void verify(Checkout checkout, long usedThisMonth);
  }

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
  private final CheckoutTravelerRepository travelerRepository;
  private final UserService userService;
  private final PaymentChargeService paymentChargeService;

  CheckoutStore(
      CheckoutRepository checkoutRepository,
      CheckoutItemRepository itemRepository,
      CheckoutStepRepository stepRepository,
      CheckoutTravelerRepository travelerRepository,
      UserService userService,
      PaymentChargeService paymentChargeService) {
    this.checkoutRepository = checkoutRepository;
    this.itemRepository = itemRepository;
    this.stepRepository = stepRepository;
    this.travelerRepository = travelerRepository;
    this.userService = userService;
    this.paymentChargeService = paymentChargeService;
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
                paymentChargeService.provider(),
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
    return withSteps(checkout, itemRepository.saveAll(items), now);
  }

  /**
   * 초안과 항목, 모든 단계(PENDING), 여행자를 한 트랜잭션으로 만든다. 단계와 멱등키는 승인 전에 정해 두고 바꾸지 않는다. 초안은 진행 중 유일 인덱스에 걸리지
   * 않는다.
   */
  @Transactional
  Snapshot createDraft(NewDraft draft, String publicId, Instant now) {
    long total = draft.items().stream().mapToLong(DraftItem::amount).sum();
    Checkout checkout =
        checkoutRepository.saveAndFlush(
            Checkout.draft(
                publicId,
                draft.userId(),
                draft.paymentMethodId(),
                paymentChargeService.provider(),
                draft.mandateId(),
                draft.searchId(),
                draft.searchVersionNo(),
                draft.orderName(),
                total,
                draft.currency(),
                draft.expiresAt(),
                now));
    List<CheckoutItem> items = new ArrayList<>();
    int itemSeq = 0;
    for (DraftItem item : draft.items()) {
      items.add(
          new CheckoutItem(
              checkout.getId(),
              ++itemSeq,
              item.merchantId(),
              item.offerId(),
              item.category(),
              item.title(),
              item.amount(),
              item.searchedAmount()));
    }
    List<CheckoutTraveler> travelers = new ArrayList<>();
    int travelerSeq = 0;
    for (TravelerSnapshot t : draft.travelers()) {
      travelers.add(
          new CheckoutTraveler(
              checkout.getId(),
              ++travelerSeq,
              t.travelerId(),
              t.nameKo(),
              t.familyName(),
              t.givenName(),
              t.birthDate(),
              t.gender(),
              t.nationality(),
              t.passportNumber(),
              t.passportExpiresOn(),
              t.passportIssuingCountry()));
    }
    travelerRepository.saveAll(travelers);
    return withSteps(checkout, itemRepository.saveAll(items), now);
  }

  /** HOLD × 항목 → COLLECT × 1 → PAY × 항목 → CONFIRM × 항목. 멱등키는 여기서 정하고 바꾸지 않는다. */
  private Snapshot withSteps(Checkout checkout, List<CheckoutItem> items, Instant now) {
    long total = checkout.getTotalAmount();
    String publicId = checkout.getPublicId();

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

  /** 진행을 맡는다. 다른 실행자가 잡고 있거나, 끝난 주문이거나, 지금 설정한 결제사의 주문이 아니면 비어 있다. 맡으면 새 토큰을 남긴다. */
  @Transactional
  Optional<Lease> claim(Long checkoutId, Instant now, Instant leaseUntil) {
    String token = UUID.randomUUID().toString();
    return checkoutRepository.claim(
                checkoutId, RUNNING, now, leaseUntil, token, paymentChargeService.provider())
            == 1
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

  /**
   * 초안을 승인한다(DRAFT → IN_PROGRESS). 회원 행과 주문 행을 잠근 뒤 {@code check}를 부르므로, 같은 회원의 승인은 한 줄로 서서 월 한도를
   * 함께 넘지 못한다. 같은 사람의 주문이 이미 진행 중이면 DB 제약에 걸린다(부르는 쪽이 {@code CHECKOUT409_3}으로 바꾼다).
   *
   * @throws GeneralException 내 주문이 아니면 {@code CHECKOUT404_1}, 초안이 아니면 {@code CHECKOUT409_1}, 견적이
   *     만료됐으면 {@code CHECKOUT409_4}, 탈퇴한 회원이면 {@code USER401_1}. {@code check}가 던진 것은 그대로
   */
  @Transactional
  Snapshot approve(Long userId, Long checkoutId, Instant now, ApprovalCheck check) {
    userService.lockActiveUser(userId);
    Checkout checkout =
        checkoutRepository
            .findOwnedForUpdate(checkoutId, userId)
            .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
    if (checkout.getStatus() != CheckoutStatus.DRAFT) {
      throw new GeneralException(CheckoutErrorCode.INVALID_STATUS);
    }
    if (checkout.isExpired(now)) {
      throw new GeneralException(CheckoutErrorCode.QUOTE_EXPIRED);
    }
    check.verify(checkout, usedThisMonth(userId, now));
    checkout.approve(paymentChargeService.provider(), now);
    checkoutRepository.saveAndFlush(checkout);
    return snapshot(checkout);
  }

  /**
   * 결제사에서 결제가 취소됐다. 완료된 주문이면 우리가 부른 취소가 아니므로(되돌리기는 완료된 주문에 하지 않는다) 수동 확인으로 돌린다. 되돌리는 중이거나 끝난 주문의
   * 취소는 우리가 부른 것이라 그대로 둔다. 여러 번 불러도 결과가 같다.
   *
   * @return 수동 확인으로 돌린 주문. 바꾼 것이 없으면 비어 있다
   * @throws GeneralException 아직 앞으로 가는 중이면 {@code CHECKOUT409_1}. 실행자가 맡고 있어 여기서 바꾸지 않는다(끝난 뒤 다시
   *     본다)
   */
  @Transactional
  Optional<Long> paymentCancelledOutside(String publicId, String paymentId, Instant now) {
    Checkout checkout = checkoutRepository.findByPublicIdForUpdate(publicId).orElse(null);
    if (checkout == null) {
      return Optional.empty();
    }
    // 결제 키로 찾지 않는다. 승인 직후 결제 키를 저장하기 전이면 "모르는 결제"로 넘겨 취소를 잃는다.
    if (checkout.getStatus() == CheckoutStatus.IN_PROGRESS) {
      throw new GeneralException(CheckoutErrorCode.INVALID_STATUS);
    }
    boolean ours =
        stepRepository.findByCheckoutIdOrderBySeqAsc(checkout.getId()).stream()
            .anyMatch(step ->
                step.getType() == CheckoutStepType.COLLECT
                    && paymentId.equals(step.getExternalId()));
    if (checkout.getStatus() != CheckoutStatus.COMPLETED || !ours) {
      return Optional.empty();
    }
    checkout.paymentCancelledOutside(CheckoutErrorCode.PAYMENT_CANCELLED_OUTSIDE.getCode(), now);
    return Optional.of(checkout.getId());
  }

  /** 이번 달(한국 시간) 승인한 주문 금액의 합. 결제 권한 월 한도에 쓴다. */
  @Transactional(readOnly = true)
  long usedThisMonth(Long userId, Instant now) {
    Instant monthStart =
        LocalDate.ofInstant(now, SEOUL).withDayOfMonth(1).atStartOfDay(SEOUL).toInstant();
    return checkoutRepository.sumApprovedSince(userId, COUNTED_FOR_LIMIT, monthStart);
  }

  @Transactional(readOnly = true)
  List<CheckoutTraveler> travelers(Long checkoutId) {
    return travelerRepository.findByCheckoutIdOrderBySeqAsc(checkoutId);
  }

  /** 탈퇴한 회원의 끝난 주문에서 여권 정보를 지운다. 탈퇴 트랜잭션 안에서 돈다. */
  @Transactional
  void clearPassports(Long userId) {
    travelerRepository.clearPassportsOfUser(userId, RUNNING);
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
    return checkoutRepository.findResumable(RUNNING, now, paymentChargeService.provider());
  }

  /** 진행 중인데 지금 설정한 결제사가 아니라 이어 갈 수 없는 주문 수. */
  @Transactional(readOnly = true)
  long runningOnOtherProvider() {
    return checkoutRepository.countByStatusInAndPaymentProviderNot(
        RUNNING, paymentChargeService.provider());
  }
}
