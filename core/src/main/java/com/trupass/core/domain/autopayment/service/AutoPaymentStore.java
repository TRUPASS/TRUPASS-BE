package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.TermsSignature;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentCharge;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentStatus;
import com.trupass.core.domain.autopayment.event.AutoPaymentNotPaidEvent;
import com.trupass.core.domain.autopayment.event.AutoPaymentReadyEvent;
import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.autopayment.repository.AutoPaymentRepository;
import com.trupass.core.domain.checkout.event.CheckoutNoticeEvent;
import com.trupass.core.domain.checkout.event.DirectCheckoutEvent;
import com.trupass.core.domain.checkout.service.CheckoutService;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.search.event.SearchChangedEvent;
import com.trupass.core.domain.search.event.SearchFinishedEvent;
import com.trupass.core.domain.search.service.SearchSentenceService;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 자동 결제를 저장하고 상태를 바꾼다. 짧은 트랜잭션만 열고 외부 호출은 하지 않는다. 상태를 바꾸는 메서드는 행을 잠그고 지금 상태를 다시 본다. */
@Component
class AutoPaymentStore {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentStore.class);

  /** 기다리거나 결제하는 중. 한 사람에 하나뿐이다(DB 부분 유니크 인덱스). */
  static final Set<AutoPaymentStatus> ACTIVE =
      EnumSet.of(
          AutoPaymentStatus.PREPARING, AutoPaymentStatus.SCHEDULED, AutoPaymentStatus.PAYING);

  private static final Set<AutoPaymentStatus> WAITING =
      EnumSet.of(AutoPaymentStatus.PREPARING, AutoPaymentStatus.SCHEDULED);

  private static final int BATCH = 50;

  private final AutoPaymentRepository repository;
  private final PriceWatchStore priceWatches;
  private final CheckoutService checkoutService;
  private final SearchSentenceService searchSentenceService;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  AutoPaymentStore(
      AutoPaymentRepository repository,
      PriceWatchStore priceWatches,
      CheckoutService checkoutService,
      SearchSentenceService searchSentenceService,
      ApplicationEventPublisher events,
      Clock clock) {
    this.repository = repository;
    this.priceWatches = priceWatches;
    this.checkoutService = checkoutService;
    this.searchSentenceService = searchSentenceService;
    this.events = events;
    this.clock = clock;
  }

  /** 검색을 시작하는 트랜잭션에 함께 적는다. 회원 행은 부르는 쪽이 이미 잠갔다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public AutoPayment reserve(
      Long userId, Long searchId, int versionNo, AutoPaymentTerms terms, TermsSignature signature) {
    return repository.save(
        new AutoPayment(
            userId,
            searchId,
            versionNo,
            terms.travelerIds(),
            terms.maxAmount(),
            terms.waitMinutes(),
            signature,
            clock.instant()));
  }

  @Transactional(readOnly = true)
  public Optional<AutoPayment> active(Long userId) {
    return repository.findByUserIdAndStatusIn(userId, ACTIVE);
  }

  @Transactional(readOnly = true)
  public Optional<AutoPayment> find(Long searchId, int versionNo) {
    return repository.findBySearchIdAndSearchVersionNo(searchId, versionNo);
  }

  /** 견적을 받을 차례인 자동 결제. 그사이 끝났으면 비어 있다. */
  @Transactional(readOnly = true)
  public Optional<AutoPayment> preparing(Long autoPaymentId) {
    return repository
        .findById(autoPaymentId)
        .filter(a -> a.getStatus() == AutoPaymentStatus.PREPARING);
  }

  /** 아직 결제를 시작하지 않은 자동 결제 전부. 회원마다 하나뿐이고 몇 분이면 끝나 많지 않다. */
  @Transactional(readOnly = true)
  public List<AutoPayment> waiting() {
    return repository.findByStatusInOrderById(WAITING);
  }

  /** 결제할 시각이 된 자동 결제를 이른 것부터. */
  @Transactional(readOnly = true)
  public List<AutoPayment> due() {
    return repository.findScheduledBefore(
        AutoPaymentStatus.SCHEDULED, clock.instant(), Limit.of(BATCH));
  }

  /**
   * 주문을 승인하는 트랜잭션에 결제를 시작했다고 함께 적는다. 줄을 잠그므로 멈추기와 겹치면 먼저 잠근 쪽만 통과한다.
   *
   * @return 그사이 끝났으면 false. 부르는 쪽이 승인을 되돌린다
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean startPaying(Long autoPaymentId) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (payment.getStatus() != AutoPaymentStatus.SCHEDULED) {
      return false;
    }
    payment.paying(clock.instant());
    return true;
  }

  /** 사용자가 서명한 조건과 맞지 않아 결제하면 안 되는 까닭. {@link #startPaying}으로 줄을 잠근 트랜잭션에서 부른다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<AutoPaymentReason> refusal(Long autoPaymentId) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (payment.getPriceWatchId() != null) {
      return priceWatches.refusal(payment);
    }
    if (signedAsIs(payment) && within(payment, clock.instant())) {
      return Optional.empty();
    }
    log.error("auto payment {} does not match the signed terms, not paying", autoPaymentId);
    return Optional.of(AutoPaymentReason.TERMS_NOT_SIGNED);
  }

  private boolean signedAsIs(AutoPayment payment) {
    return payment.getMaxAmount() != null
        && AutoPaymentPayload.signedAsIs(
            payment,
            new AutoPaymentTerms(
                searchSentenceService.sentences(
                    payment.getUserId(), payment.getSearchId(), payment.getSearchVersionNo()),
                payment.getTravelerIds(),
                payment.getMaxAmount(),
                Money.KRW,
                payment.getWaitMinutes()));
  }

  /** 결제할 금액과 기다린 시간이 조건 안에 있는가. */
  private static boolean within(AutoPayment payment, Instant now) {
    return payment.getAmount() != null
        && payment.getMaxAmount() != null
        && payment.getAmount() <= payment.getMaxAmount()
        && Money.KRW.equals(payment.getCurrency())
        && payment.getNoticeSentAt() != null
        && !now.isBefore(payment.getNoticeSentAt().plus(payment.getWait()));
  }

  /** 결제 직전 확인에서 막혀 끝낸다. 그사이 끝났거나 결제를 시작했으면 아무것도 하지 않는다. */
  @Transactional
  public void notPaid(Long autoPaymentId, AutoPaymentReason reason) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (payment.getStatus() != AutoPaymentStatus.SCHEDULED) {
      return;
    }
    if (nextRound(payment, reason)) {
      skip(payment, reason, clock.instant());
    } else {
      payment.notPaid(reason, clock.instant());
      priceWatches.settle(payment);
      announceNotPaid(payment);
    }
    log.info("auto payment {} not paid: {}", autoPaymentId, reason);
  }

  /** 주문 결과를 적는 트랜잭션에 자동 결제의 결과를 함께 적는다. 이미 끝난 뒤의 소식(예약 취소 등)은 적지 않는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onCheckoutNotice(CheckoutNoticeEvent event) {
    AutoPayment payment =
        repository
            .findByCheckoutIdForUpdate(event.checkoutId(), AutoPaymentStatus.PAYING)
            .orElse(null);
    if (payment == null) {
      return;
    }
    Instant now = clock.instant();
    switch (event.notice()) {
      case CONFIRMED -> payment.completed(now);
      case FAILED -> {
        CheckoutService.Failure failure = checkoutService.failure(event.checkoutId());
        payment.failed(
            reason(failure),
            failure.refunded() ? AutoPaymentCharge.REFUNDED : AutoPaymentCharge.NONE,
            now);
      }
      case UNDER_REVIEW ->
          payment.failed(AutoPaymentReason.UNDER_REVIEW, AutoPaymentCharge.UNDER_REVIEW, now);
      case CANCELLED, CANCELLATION_REJECTED -> {
        // 확정된 뒤에만 온다. 그때는 이미 COMPLETED라 여기에 오지 않는다.
        return;
      }
    }
    priceWatches.settle(payment);
    log.info(
        "auto payment {} finished: {} {}",
        payment.getId(),
        payment.getStatus(),
        payment.getReason());
  }

  private static AutoPaymentReason reason(CheckoutService.Failure failure) {
    if (failure.paymentError() == null) {
      return AutoPaymentReason.BOOKING_FAILED;
    }
    if (failure.paymentError().equals(PaymentErrorCode.PAYMENT_REJECTED.getCode())) {
      return AutoPaymentReason.CARD_DECLINED;
    }
    return failure.paymentError().equals(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND.getCode())
        ? AutoPaymentReason.CARD_UNAVAILABLE
        : AutoPaymentReason.PAYMENT_FAILED;
  }

  private void skip(AutoPayment payment, AutoPaymentReason reason, Instant now) {
    if (nextRound(payment, reason)) {
      payment.skipRound(reason, now);
    } else {
      payment.skip(reason, now);
      announceNotPaid(payment);
    }
    priceWatches.settle(payment);
  }

  /** 조건부 자동 결제가 넘겼고 이번 회차에만 맞지 않았다. */
  private static boolean nextRound(AutoPayment payment, AutoPaymentReason reason) {
    return payment.getPriceWatchId() != null && PriceWatchPolicy.waitsForNextRound(reason);
  }

  private void announceNotPaid(AutoPayment payment) {
    events.publishEvent(
        new AutoPaymentNotPaidEvent(
            payment.getUserId(),
            payment.getSearchId(),
            payment.getOrderName() == null ? "AI 자동 결제" : payment.getOrderName()));
  }

  /** 검색 결과를 적는 트랜잭션에 함께 적는다. 끝났으면 메일 기한을 정하고, 실패했거나 취소했으면 결제하지 않고 끝낸다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onSearchFinished(SearchFinishedEvent event) {
    AutoPayment payment =
        repository
            .findBySearchForUpdate(event.searchId(), event.versionNo())
            .filter(a -> a.getStatus() == AutoPaymentStatus.PREPARING)
            .orElse(null);
    if (payment == null) {
      return;
    }
    Instant now = clock.instant();
    switch (event.status()) {
      case COMPLETED -> {
        payment.searchCompleted(now.plus(AutoPaymentPolicy.NOTICE_LIMIT), now);
        events.publishEvent(new AutoPaymentReadyEvent(payment.getId()));
      }
      case CANCELED -> stop(payment, AutoPaymentReason.SEARCH_CANCELED);
      case FAILED -> skip(payment, AutoPaymentReason.SEARCH_FAILED, now);
      case IN_PROGRESS, NEEDS_INPUT ->
          throw new IllegalArgumentException("search is not finished: " + event);
    }
  }

  /** 견적을 적는다. 그사이 끝났으면 적지 않고 false를 돌려준다. */
  @Transactional
  public boolean quoted(Long autoPaymentId, AutoPayment.Quote quote) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (payment.getStatus() != AutoPaymentStatus.PREPARING) {
      return false;
    }
    payment.quoted(quote, clock.instant());
    return true;
  }

  /** 메일을 보내기 전에 멈추기 링크의 해시를 적고, 메일을 보내야 하는 기한을 돌려준다. 그사이 끝났으면 비어 있다. */
  @Transactional
  public Optional<Instant> issueCancelToken(Long autoPaymentId, String hash) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (payment.getStatus() != AutoPaymentStatus.PREPARING) {
      return Optional.empty();
    }
    payment.cancelTokenIssued(hash, clock.instant());
    return Optional.of(Objects.requireNonNull(payment.getNoticeDeadlineAt()));
  }

  /** 이때 결제하면 사용자가 동의하지 않은 밤에 결제하게 되는가. */
  @Transactional(readOnly = true)
  public boolean nightBlocked(AutoPayment payment, Instant payAt) {
    return priceWatches.nightBlocked(payment, payAt);
  }

  /** 안내 메일을 보냈다. 지금부터 결제할 때까지 센다. 보내는 데 오래 걸려 기한을 넘겼거나 견적이 모자라면 결제하지 않는다. 그사이 끝났으면 아무것도 하지 않는다. */
  @Transactional
  public void noticeSent(Long autoPaymentId) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (payment.getStatus() != AutoPaymentStatus.PREPARING) {
      return;
    }
    Instant now = clock.instant();
    Instant scheduledAt = now.plus(payment.getWait());
    if (now.isAfter(payment.getNoticeDeadlineAt())) {
      skip(payment, AutoPaymentReason.NOTICE_NOT_SENT, now);
    } else if (!scheduledAt.isBefore(payment.getQuoteExpiresAt())) {
      skip(payment, AutoPaymentReason.QUOTE_TOO_SHORT, now);
    } else {
      payment.noticeSent(now, scheduledAt);
    }
    log.info("auto payment {} notice sent: {}", autoPaymentId, payment.getStatus());
  }

  /** 화면에서 멈춘다. 내 것이 아니면 {@code AUTOPAY404_1}, 결제를 시작했으면 {@code AUTOPAY409_2}. */
  @Transactional
  public AutoPayment cancelByUser(Long userId, Long autoPaymentId) {
    return cancel(
        repository
            .findByIdForUpdate(autoPaymentId)
            .filter(a -> a.getUserId().equals(userId))
            .orElseThrow(() -> new GeneralException(AutoPaymentErrorCode.AUTO_PAYMENT_NOT_FOUND)),
        AutoPaymentReason.USER);
  }

  /** 메일 링크로 멈춘다. 없는 토큰이면 {@code AUTOPAY404_2}, 결제를 시작했으면 {@code AUTOPAY409_2}. */
  @Transactional
  public AutoPayment cancelByToken(String hash) {
    return cancel(
        repository
            .findByCancelTokenHashForUpdate(hash)
            .orElseThrow(() -> new GeneralException(AutoPaymentErrorCode.CANCEL_LINK_NOT_FOUND)),
        AutoPaymentReason.MAIL_LINK);
  }

  private AutoPayment cancel(AutoPayment payment, AutoPaymentReason reason) {
    switch (payment.getStatus()) {
      case PREPARING, SCHEDULED -> stop(payment, reason);
      case PAYING, COMPLETED, FAILED ->
          throw new GeneralException(AutoPaymentErrorCode.ALREADY_PAYING);
      case CANCELLED, SKIPPED -> {
        // 버튼을 두 번 눌렀거나 이미 결제하지 않고 끝났다.
      }
    }
    return payment;
  }

  /** 조합을 바꾸거나 수정 요청을 보내는 트랜잭션에서 그 검색의 자동 결제를 멈춘다. 결제를 시작했으면 그대로 둔다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onSearchChanged(SearchChangedEvent event) {
    AutoPaymentReason reason =
        switch (event.change()) {
          case COMBINATION -> AutoPaymentReason.COMBINATION_CHANGED;
          case REVISION -> AutoPaymentReason.REVISION_REQUESTED;
        };
    repository
        .findBySearchIdForUpdate(event.searchId(), WAITING)
        .forEach(payment -> stop(payment, reason));
  }

  /** 직접 결제를 시작하기 전에 멈춘다. 다른 검색의 자동 결제여도 멈춘다. 결제를 시작했으면 그대로 두고, 진행 중인 주문이 있다는 오류가 막는다. */
  @EventListener
  @Transactional
  public void onDirectCheckout(DirectCheckoutEvent event) {
    repository
        .findByUserIdForUpdate(event.userId(), WAITING)
        .ifPresent(payment -> stop(payment, AutoPaymentReason.DIRECT_PAYMENT));
  }

  /** 탈퇴하면 멈추고 여행자 번호와 메일 링크를 지운다. 탈퇴 트랜잭션 안에서 돈다. */
  @EventListener
  @Transactional
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    repository
        .findByUserIdForUpdate(event.userId(), WAITING)
        .ifPresent(payment -> stop(payment, AutoPaymentReason.WITHDRAWN));
    repository.clearPersonal(event.userId());
    // 자동 결제를 먼저 잠근다(PriceWatchStore와 같은 순서).
    priceWatches.withdraw(event.userId());
  }

  private void stop(AutoPayment payment, AutoPaymentReason reason) {
    payment.cancel(reason, clock.instant());
    priceWatches.settle(payment);
    log.info("auto payment {} cancelled: {}", payment.getId(), reason);
  }

  /** 결제하지 않고 끝낸다. 이미 끝났거나 결제를 시작했으면 아무것도 하지 않는다. */
  @Transactional
  public boolean skip(Long autoPaymentId, AutoPaymentReason reason) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (!payment.getStatus().waiting()) {
      return false;
    }
    skip(payment, reason, clock.instant());
    log.info("auto payment {} skipped: {}", autoPaymentId, reason);
    return true;
  }
}
