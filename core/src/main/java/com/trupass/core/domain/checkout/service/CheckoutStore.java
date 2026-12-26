package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutItem;
import com.trupass.core.domain.checkout.entity.CheckoutStep;
import com.trupass.core.domain.checkout.entity.CheckoutTraveler;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.event.CheckoutCancelledEvent;
import com.trupass.core.domain.checkout.event.CheckoutCompletedEvent;
import com.trupass.core.domain.checkout.event.CheckoutNoticeEvent;
import com.trupass.core.domain.checkout.event.CheckoutNoticeEvent.Notice;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.repository.CheckoutItemRepository;
import com.trupass.core.domain.checkout.repository.CheckoutRepository;
import com.trupass.core.domain.checkout.repository.CheckoutStepRepository;
import com.trupass.core.domain.checkout.repository.CheckoutTravelerRepository;
import com.trupass.core.domain.checkout.repository.CheckoutTripRepository;
import com.trupass.core.domain.ledger.entity.enums.LedgerEntryType;
import com.trupass.core.domain.ledger.service.LedgerService;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.domain.traveler.service.TravelerSnapshot;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongFunction;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문 저장과 상태 바꾸기. 짧은 트랜잭션만 열고 외부 호출은 하지 않는다(규칙 6). 판매자 · PG 호출은 {@link CheckoutRunner}가 이 메서드들 사이에서
 * 트랜잭션 밖에서 한다.
 */
@Component
class CheckoutStore {
  private static final Logger log = LoggerFactory.getLogger(CheckoutStore.class);

  /** 실행자가 맡아 끝까지 진행해야 하는 상태. */
  static final Set<CheckoutStatus> RUNNING =
      EnumSet.of(
          CheckoutStatus.IN_PROGRESS, CheckoutStatus.COMPENSATING, CheckoutStatus.CANCELLING);

  /** 예약하거나 되돌리는 중이라 판매자에게 여행자 여권 정보가, 결제사에 카드의 결제 토큰이 필요할 수 있는 상태. */
  static final Set<CheckoutStatus> BOOKING =
      EnumSet.of(CheckoutStatus.IN_PROGRESS, CheckoutStatus.COMPENSATING);

  /**
   * 진행을 맡은 실행자 한 명의 lease. 상태를 기록하는 메서드는 모두 이것을 받아, 주문 행을 잠근 뒤 {@code token}이 지금 맡은 실행자의 것인지
   * 확인한다(펜싱). 다르면 {@link LeaseLostException}을 던진다.
   */
  record Lease(Long checkoutId, String token) {}

  /** 결제 권한 월 한도에 세는 상태: 승인한 뒤 돈이 나갔거나 나갈 수 있는 주문(취소했으면 돌려준 돈을 뺀다). 되돌려 끝난 주문과 초안은 세지 않는다. */
  static final Set<CheckoutStatus> COUNTED_FOR_LIMIT =
      EnumSet.of(
          CheckoutStatus.IN_PROGRESS,
          CheckoutStatus.COMPENSATING,
          CheckoutStatus.COMPLETED,
          CheckoutStatus.NEEDS_MANUAL_REVIEW,
          CheckoutStatus.CANCELLING,
          CheckoutStatus.CANCELLED);

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  /** 초안 항목 하나. {@code amount}는 판매자 견적, {@code searchedAmount}는 검색에서 본 금액. */
  record DraftItem(
      String merchantId,
      String offerId,
      OfferCategory category,
      String title,
      long amount,
      long searchedAmount) {}

  /** 새 초안. {@code trip}은 주문 번호를 받아 여행 복사본을 만든다(번호는 저장할 때 정해진다). */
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
      List<TravelerSnapshot> travelers,
      Instant personalInfoAgreedAt,
      LongFunction<CheckoutTrip> trip) {}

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
  private final CheckoutTripRepository tripRepository;
  private final UserService userService;
  private final LedgerService ledgerService;
  private final PaymentChargeService paymentChargeService;
  private final ApplicationEventPublisher events;

  CheckoutStore(
      CheckoutRepository checkoutRepository,
      CheckoutItemRepository itemRepository,
      CheckoutStepRepository stepRepository,
      CheckoutTravelerRepository travelerRepository,
      CheckoutTripRepository tripRepository,
      UserService userService,
      PaymentChargeService paymentChargeService,
      LedgerService ledgerService,
      ApplicationEventPublisher events) {
    this.checkoutRepository = checkoutRepository;
    this.itemRepository = itemRepository;
    this.stepRepository = stepRepository;
    this.travelerRepository = travelerRepository;
    this.tripRepository = tripRepository;
    this.userService = userService;
    this.ledgerService = ledgerService;
    this.paymentChargeService = paymentChargeService;
    this.events = events;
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
   * 초안과 항목, 모든 단계(PENDING), 여행자, 여행(내 여행에 보일 복사본)을 한 트랜잭션으로 만든다. 단계와 멱등키는 승인 전에 정해 두고 바꾸지 않는다. 초안은
   * 진행 중 유일 인덱스에 걸리지 않는다.
   *
   * <p>여행자의 여권 정보를 복사하므로 회원 행을 먼저 잠근다. 탈퇴와 겹치면 초안이 먼저일 때 탈퇴가 그 사본까지 지우고, 탈퇴가 먼저일 때 초안을 만들지 않는다.
   *
   * @throws GeneralException 그사이 탈퇴했으면 {@code USER401_1}
   */
  @Transactional
  Snapshot createDraft(NewDraft draft, String publicId, Instant now) {
    userService.lockActiveUser(draft.userId());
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
                draft.personalInfoAgreedAt(),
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
    tripRepository.save(draft.trip().apply(checkout.getId()));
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
   * 함께 넘지 못한다.
   *
   * <p>진행 중인 주문이 없는 것을 {@code check}보다 먼저 본다. 그래야 {@code check}가 보는 확정된 여행에, 방금까지 진행하던 주문이 빠지지 않는다.
   *
   * @param auto 사용자가 아니라 AI 자동 결제가 승인하는가
   * @param clock 잠근 뒤에 읽는다. 잠금을 기다리는 사이 견적이 만료될 수 있다
   * @throws GeneralException 내 주문이 아니면 {@code CHECKOUT404_1}, 초안이 아니면 {@code CHECKOUT409_1}, 견적이
   *     만료됐으면 {@code CHECKOUT409_4}, 다른 주문이 진행 중이면 {@code CHECKOUT409_3}, 탈퇴한 회원이면 {@code
   *     USER401_1}. {@code check}가 던진 것은 그대로
   */
  @Transactional
  Snapshot approve(Long userId, Long checkoutId, boolean auto, Clock clock, ApprovalCheck check) {
    userService.lockActiveUser(userId);
    Checkout checkout =
        checkoutRepository
            .findOwnedForUpdate(checkoutId, userId)
            .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
    if (checkout.getStatus() != CheckoutStatus.DRAFT) {
      throw new GeneralException(CheckoutErrorCode.INVALID_STATUS);
    }
    Instant now = clock.instant();
    if (checkout.isExpired(now)) {
      throw new GeneralException(CheckoutErrorCode.QUOTE_EXPIRED);
    }
    if (checkoutRepository.existsByUserIdAndStatusIn(userId, BOOKING)) {
      throw new GeneralException(CheckoutErrorCode.ALREADY_RUNNING);
    }
    check.verify(checkout, usedThisMonth(userId, now));
    checkout.approve(paymentChargeService.provider(), auto, now);
    checkoutRepository.saveAndFlush(checkout);
    return snapshot(checkout);
  }

  /**
   * 결제사에서 결제가 취소됐다. 원장에 적힌 환불보다 많이 취소됐으면 그 차이는 우리가 적지 못한 취소다(결제사 화면에서 취소했거나, 우리가 부른 취소의 응답을 잃었다).
   * 차이를 원장에 적고, 완료된 주문이면 수동 확인으로 돌린다. 여러 번 불러도 결과가 같다.
   *
   * @param cancelledTotal 그 결제에서 지금까지 취소된 금액의 합
   * @return 원장에 새로 적은 주문. 적은 것이 없으면 비어 있다
   * @throws GeneralException 아직 진행 중이면(되돌리는 중 포함) {@code CHECKOUT409_1}. 실행자가 맡고 있어 여기서 적지 않는다(끝난 뒤
   *     다시 본다)
   */
  @Transactional
  Optional<Long> paymentCancelledOutside(
      String publicId, String paymentId, Money cancelledTotal, Instant now) {
    Checkout checkout = checkoutRepository.findByPublicIdForUpdate(publicId).orElse(null);
    if (checkout == null) {
      return Optional.empty();
    }
    // 결제 키로 찾지 않는다. 승인 직후 결제 키를 저장하기 전이면 "모르는 결제"로 넘겨 취소를 잃는다.
    if (checkout.isRunning()) {
      throw new GeneralException(CheckoutErrorCode.INVALID_STATUS);
    }
    Long checkoutId = checkout.getId();
    CheckoutStep collect =
        stepRepository.findByCheckoutIdOrderBySeqAsc(checkoutId).stream()
            .filter(step -> step.getType() == CheckoutStepType.COLLECT)
            .findFirst()
            .orElseThrow();
    if (collect.getExternalId() != null && !paymentId.equals(collect.getExternalId())) {
      return Optional.empty();
    }
    long unrecorded = cancelledTotal.amount() - ledgerService.customerRefunded(checkoutId);
    if (unrecorded <= 0) {
      return Optional.empty();
    }
    recordMissingPayments(checkoutId);
    if (collect.getExternalId() == null) {
      // 승인 응답을 잃어 결제 키를 끝내 알지 못한 주문이다. 결제사가 이 주문번호의 결제라고 했으니 결제도 있었던 것이다.
      recordPaid(collect, paymentId, now);
    }
    // 누적 취소액을 키에 넣어, 밖에서 여러 번 나눠 취소해도 한 번씩 적는다.
    ledgerService.record(
        IdempotencyKey.of(
            publicId, IdempotencyKey.PLATFORM, "OUTSIDE_REFUND_" + cancelledTotal.amount()),
        checkoutId,
        LedgerEntryType.CUSTOMER_REFUND,
        IdempotencyKey.PLATFORM,
        new Money(unrecorded, cancelledTotal.currency()),
        paymentId,
        now);
    if (checkout.getStatus() == CheckoutStatus.COMPLETED) {
      checkout.paymentCancelledOutside(CheckoutErrorCode.PAYMENT_CANCELLED_OUTSIDE.getCode(), now);
      notice(checkout, Notice.UNDER_REVIEW);
    }
    return Optional.of(checkoutId);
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

  /** {@link CheckoutService#failure}. */
  @Transactional(readOnly = true)
  CheckoutService.Failure failure(Long checkoutId) {
    String paymentError =
        stepRepository.findByCheckoutIdOrderBySeqAsc(checkoutId).stream()
            .filter(step -> step.getType() == CheckoutStepType.COLLECT)
            .map(CheckoutStep::getErrorCode)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    return new CheckoutService.Failure(
        paymentError, ledgerService.customerRefunded(checkoutId) > 0);
  }

  /** 주문한 여행의 복사본. V25 전에 만든 주문은 없다. */
  @Transactional(readOnly = true)
  Optional<CheckoutTrip> trip(Long checkoutId) {
    return tripRepository.findById(checkoutId);
  }

  /**
   * 탈퇴한 회원들의 주문에서 여권 정보를 지운다. 예약하거나 되돌리는 중인 주문은 판매자에게 넘겨야 해서 남긴다.
   *
   * @return 지운 여행자 수
   */
  @Transactional
  int clearPassports(Collection<Long> withdrawnUserIds) {
    return travelerRepository.clearPassportsOfUsers(withdrawnUserIds, BOOKING);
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

  /** 단계 성공. 돈이 움직인 단계(COLLECT · PAY)면 원장에도 함께 적는다. */
  @Transactional
  void succeeded(Lease lease, Long stepId, String externalId, Instant now) {
    CheckoutStep step = fencedStep(lease, stepId);
    step.succeeded(externalId, now);
    recordPaid(step, externalId, now);
  }

  /** 예약이 확정됐다. 여행자가 쓰는 예약번호가 따로 있으면 항목에 적는다. */
  @Transactional
  void confirmed(
      Lease lease, Long stepId, String bookingId, @Nullable String reference, Instant now) {
    CheckoutStep step = fencedStep(lease, stepId);
    step.succeeded(bookingId, now);
    itemRepository.findById(step.getItemId()).orElseThrow().confirmed(reference);
  }

  /**
   * 성공한 COLLECT · PAY 가운데 원장에 없는 것을 단계 기록으로 채운다. 원장이 생기기 전에 결제된 주문이 빈 원장의 잔액 0으로 "정산이 맞다"고 닫히지 않게
   * 한다. 이미 있으면 아무것도 하지 않는다.
   */
  private void recordMissingPayments(Long checkoutId) {
    for (CheckoutStep step : stepRepository.findByCheckoutIdOrderBySeqAsc(checkoutId)) {
      if (step.getStatus() == CheckoutStepStatus.SUCCEEDED) {
        recordPaid(step, step.getExternalId(), step.getUpdatedAt());
      }
    }
  }

  /** COLLECT · PAY가 옮긴 돈을 원장에 적는다. 키는 단계의 멱등키라 여러 번 불러도 한 번만 남는다. */
  private void recordPaid(CheckoutStep step, String externalId, Instant now) {
    LedgerEntryType type =
        switch (step.getType()) {
          case COLLECT -> LedgerEntryType.CUSTOMER_PAYMENT;
          case PAY -> LedgerEntryType.MERCHANT_PAYMENT;
          case HOLD, CONFIRM -> null;
        };
    if (type == null) {
      return;
    }
    Checkout checkout = checkoutRepository.findById(step.getCheckoutId()).orElseThrow();
    ledgerService.record(
        new IdempotencyKey(step.getIdempotencyKey()),
        checkout.getId(),
        type,
        step.getMerchantId(),
        new Money(step.getAmount(), checkout.getCurrency()),
        externalId,
        now);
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

  /**
   * 판매자에게서 대금을 돌려받았다. 그 항목의 PAY · CONFIRM · HOLD를 되돌림으로 적고 원장에 환불을 적는다. 대금을 보냈는지 모르던 PAY였으면, 돌려받았다는
   * 것은 보냈다는 뜻이므로 지급도 함께 적는다.
   *
   * @param refunded 판매자가 돌려준 금액. 돌려주지 않았으면(예약만 취소) null
   */
  @Transactional
  void merchantRefunded(
      Lease lease,
      CheckoutItem item,
      List<Long> stepIds,
      String bookingId,
      @Nullable Money refunded,
      Instant now) {
    Checkout checkout = fence(lease);
    for (Long stepId : stepIds) {
      CheckoutStep step = fencedStep(lease, stepId);
      recordPaid(step, step.getExternalId(), now);
      step.compensated(now);
    }
    if (refunded != null && refunded.amount() > 0) {
      ledgerService.record(
          IdempotencyKey.of(checkout.getPublicId(), item.getMerchantId(), "REFUND"),
          checkout.getId(),
          LedgerEntryType.MERCHANT_REFUND,
          item.getMerchantId(),
          refunded,
          bookingId,
          now);
    }
  }

  /**
   * 사용자 결제를 취소했다. COLLECT를 되돌림으로 적고 원장에 환불을 적는다. 금액은 이번에 취소한 금액이 아니라 지금까지 취소된 전부에서 이미 적은 환불을 뺀 값이다.
   * 되돌리기 전에 결제사 화면에서 일부를 취소했으면 이번 취소액만으로는 모자란다.
   *
   * @param remaining 취소한 뒤 그 결제에 남은 금액
   */
  @Transactional
  void customerRefunded(Lease lease, Long stepId, String paymentId, Money remaining, Instant now) {
    Checkout checkout = fence(lease);
    recordMissingPayments(checkout.getId());
    fencedStep(lease, stepId).compensated(now);
    long refunded =
        checkout.getTotalAmount()
            - remaining.amount()
            - ledgerService.customerRefunded(checkout.getId());
    if (refunded <= 0) {
      return;
    }
    ledgerService.record(
        IdempotencyKey.of(checkout.getPublicId(), IdempotencyKey.PLATFORM, "REFUND"),
        checkout.getId(),
        LedgerEntryType.CUSTOMER_REFUND,
        IdempotencyKey.PLATFORM,
        new Money(refunded, remaining.currency()),
        paymentId,
        now);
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

  /**
   * 끝낸다. 잡고 있던 진행(토큰 포함)도 놓는다. 완료 · 되돌림 완료로 닫으려면 원장에서 사용자에게서 맡은 돈이 0이어야 한다. 0이 아니면 돌려주거나 지급할 돈이 남은
   * 것이라 수동 확인으로 닫는다. 완료로 닫으면 같은 트랜잭션에서 {@link CheckoutCompletedEvent}를 발행한다.
   *
   * @return 실제로 닫은 상태
   */
  @Transactional
  CheckoutStatus finish(Lease lease, CheckoutStatus status, Instant now) {
    Checkout checkout = fence(lease);
    recordMissingPayments(checkout.getId());
    long deposit = ledgerService.customerDeposit(checkout.getId());
    if (status == CheckoutStatus.NEEDS_MANUAL_REVIEW || deposit == 0) {
      checkout.finish(status, now);
      if (status == CheckoutStatus.COMPLETED) {
        events.publishEvent(new CheckoutCompletedEvent(checkout.getId(), checkout.getUserId()));
      }
      notice(
          checkout,
          switch (status) {
            case COMPLETED -> Notice.CONFIRMED;
            case COMPENSATED -> Notice.FAILED;
            default -> Notice.UNDER_REVIEW;
          });
      return status;
    }
    log.error(
        "ledger does not settle: checkout={} wanted={} customerDeposit={}",
        checkout.getId(),
        status,
        deposit);
    checkout.finishUnsettled(CheckoutErrorCode.LEDGER_UNSETTLED.getCode(), now);
    notice(checkout, Notice.UNDER_REVIEW);
    return CheckoutStatus.NEEDS_MANUAL_REVIEW;
  }

  // ---------------------------------------------------------------- 예약 취소

  /** 내 주문과 그 여행을 읽어 지금 취소할 수 있는지 본다. 규칙은 {@link #startCancellation}과 같다. */
  @Transactional(readOnly = true)
  Snapshot loadCancellable(Long userId, Long checkoutId, Instant now) {
    Snapshot snapshot =
        loadOwned(userId, checkoutId)
            .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
    requireCancellable(snapshot.checkout(), now);
    return snapshot;
  }

  /**
   * 취소를 시작한다(COMPLETED → CANCELLING). 주문 행을 잠그므로 두 번 눌러도 하나만 통과한다.
   *
   * @param agreedRefund 사용자가 확인한 환불 금액
   * @throws GeneralException 내 주문이 아니면 {@code CHECKOUT404_1}, 완료된 주문이 아니면 {@code CHECKOUT409_1},
   *     출발일이 됐으면 {@code CHECKOUT409_7}
   */
  @Transactional
  Snapshot startCancellation(Long userId, Long checkoutId, long agreedRefund, Instant now) {
    Checkout checkout =
        checkoutRepository
            .findOwnedForUpdate(checkoutId, userId)
            .orElseThrow(() -> new GeneralException(CheckoutErrorCode.CHECKOUT_NOT_FOUND));
    requireCancellable(checkout, now);
    checkout.requestCancellation(agreedRefund, now);
    return snapshot(checkoutRepository.saveAndFlush(checkout));
  }

  private void requireCancellable(Checkout checkout, Instant now) {
    if (checkout.getStatus() != CheckoutStatus.COMPLETED) {
      throw new GeneralException(CheckoutErrorCode.INVALID_STATUS);
    }
    CheckoutTrip trip =
        tripRepository
            .findById(checkout.getId())
            .orElseThrow(() -> new GeneralException(CheckoutErrorCode.INVALID_STATUS));
    if (!trip.cancellableOn(LocalDate.ofInstant(now, SEOUL))) {
      throw new GeneralException(CheckoutErrorCode.CANCEL_DEADLINE_PASSED);
    }
  }

  /**
   * 취소를 한 번 이어 간다.
   *
   * @return 이번 요청을 이어 간 횟수(이번 포함)
   */
  @Transactional
  int cancellationAttempted(Lease lease, Instant now) {
    Checkout checkout = fence(lease);
    checkout.cancellationAttempted(now);
    return checkout.getCancelAttempts();
  }

  /** 취소하며 외부를 부르기 직전. 진행을 늘린다. 다른 실행자에게 넘어갔으면 {@link LeaseLostException}. */
  @Transactional
  void extendLease(Lease lease, Instant leaseUntil) {
    fence(lease);
    checkoutRepository.extendLease(lease.checkoutId(), lease.token(), leaseUntil);
  }

  /** 판매자 예약이 취소됐다. 돌려받은 돈을 원장에 적는다. 통화가 주문과 다르면 돌려받은 돈을 셀 수 없어 사람이 확인하게 남긴다. */
  @Transactional
  void itemCancelled(
      Lease lease, Long itemId, String bookingId, @Nullable Money refunded, Instant now) {
    Checkout checkout = fence(lease);
    CheckoutItem item = itemOf(lease, itemId);
    if (refunded != null && !refunded.currency().equals(checkout.getCurrency())) {
      item.cancelled(0, CheckoutErrorCode.AMOUNT_MISMATCH.getCode(), now);
      return;
    }
    long amount = refunded == null ? 0 : refunded.amount();
    item.cancelled(amount, null, now);
    if (amount > 0) {
      ledgerService.record(
          IdempotencyKey.of(checkout.getPublicId(), item.getMerchantId(), "REFUND"),
          checkout.getId(),
          LedgerEntryType.MERCHANT_REFUND,
          item.getMerchantId(),
          refunded,
          bookingId,
          now);
    }
  }

  /** 판매자 예약을 취소하지 못했다(거절됐거나 취소됐는지 모른다). */
  @Transactional
  void itemCancelFailed(Lease lease, Long itemId, String errorCode) {
    fence(lease);
    itemOf(lease, itemId).cancelFailed(errorCode);
  }

  /**
   * 판매자가 취소를 거절했다. 아직 아무 예약도 취소되지 않았고 결과를 모르는 것도 없으면, 예약을 그대로 두고 완료 상태로 돌아간다.
   *
   * @return 돌아갔으면 true. 이미 취소된(또는 취소됐는지 모르는) 예약이 있으면 아무것도 하지 않고 false
   */
  @Transactional
  boolean rejectCancellation(Lease lease, String errorCode, Instant now) {
    Checkout checkout = fence(lease);
    boolean untouched =
        itemRepository.findByCheckoutIdOrderBySeqAsc(lease.checkoutId()).stream()
            .allMatch(item -> !item.isCancelled() && item.getCancelError() == null);
    if (untouched) {
      checkout.cancellationRejected(errorCode, now);
      notice(checkout, Notice.CANCELLATION_REJECTED);
    }
    return untouched;
  }

  /**
   * 취소하며 사용자에게 돌려줬다. 원장에 적고 주문에 금액을 남긴다. 돌려줄 돈이 없으면 {@code paymentId} 없이 0으로 부른다.
   *
   * @param amount 이번에 돌려준 금액
   */
  @Transactional
  void customerRefundedByCancellation(
      Lease lease, @Nullable String paymentId, long amount, Instant now) {
    Checkout checkout = fence(lease);
    recordMissingPayments(checkout.getId());
    checkout.refunded(amount, now);
    if (amount > 0) {
      ledgerService.record(
          IdempotencyKey.of(checkout.getPublicId(), IdempotencyKey.PLATFORM, "CANCEL_REFUND"),
          checkout.getId(),
          LedgerEntryType.CUSTOMER_REFUND,
          IdempotencyKey.PLATFORM,
          new Money(amount, checkout.getCurrency()),
          paymentId,
          now);
    }
  }

  /**
   * 취소를 끝낸다. 예약이 모두 취소됐고, 사용자가 확인한 금액 이상을 돌려줬고, 원장에서 맡은 돈이 0이면 {@code CANCELLED}로 닫고 {@link
   * CheckoutCancelledEvent}를 발행한다. 아니면 수동 확인으로 닫는다.
   *
   * @param refundError 사용자 환불에 실패한 코드. 환불했으면 null
   * @return 실제로 닫은 상태
   */
  @Transactional
  CheckoutStatus finishCancellation(Lease lease, @Nullable String refundError, Instant now) {
    Checkout checkout = fence(lease);
    recordMissingPayments(checkout.getId());
    String error = refundError;
    if (error == null) {
      error =
          itemRepository.findByCheckoutIdOrderBySeqAsc(lease.checkoutId()).stream()
              .map(CheckoutItem::getCancelError)
              .filter(Objects::nonNull)
              .findFirst()
              .orElse(null);
    }
    if (error == null && ledgerService.customerDeposit(checkout.getId()) != 0) {
      error = CheckoutErrorCode.LEDGER_UNSETTLED.getCode();
    }
    if (error == null && checkout.getRefundedAmount() < checkout.getCancelAgreedRefund()) {
      error = CheckoutErrorCode.REFUND_CHANGED.getCode();
    }
    checkout.finishCancellation(error, now);
    if (error == null) {
      events.publishEvent(new CheckoutCancelledEvent(checkout.getId(), checkout.getUserId()));
    }
    notice(checkout, error == null ? Notice.CANCELLED : Notice.UNDER_REVIEW);
    return checkout.getStatus();
  }

  /** 사용자에게 알릴 결과를 같은 트랜잭션에서 알린다. */
  private void notice(Checkout checkout, Notice notice) {
    events.publishEvent(
        new CheckoutNoticeEvent(
            checkout.getId(), checkout.getUserId(), checkout.getOrderName(), notice));
  }

  private CheckoutItem itemOf(Lease lease, Long itemId) {
    CheckoutItem item = itemRepository.findById(itemId).orElseThrow();
    if (!item.getCheckoutId().equals(lease.checkoutId())) {
      throw new IllegalArgumentException("item " + itemId + " is not in " + lease.checkoutId());
    }
    return item;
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

  /**
   * 승인 기한이 {@code before}보다 앞선 초안을 많아야 {@code limit}개 지운다. 항목 · 단계 · 여행자 · 여행도 함께 지워진다.
   *
   * @return 지운 초안 수
   */
  @Transactional
  int purgeDrafts(Instant before, int limit) {
    return checkoutRepository.deleteExpiredDrafts(before, limit);
  }

  /** 진행 중인데 지금 설정한 결제사가 아니라 이어 갈 수 없는 주문 수. */
  @Transactional(readOnly = true)
  long runningOnOtherProvider() {
    return checkoutRepository.countByStatusInAndPaymentProviderNot(
        RUNNING, paymentChargeService.provider());
  }
}
