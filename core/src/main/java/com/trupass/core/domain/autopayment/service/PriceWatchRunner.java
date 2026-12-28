package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.search.service.SearchWatchService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 차례가 된 조건부 자동 결제의 회차를 시작한다({@code trupass.auto-payment.price-watch.check-interval}, 기본 1분마다).
 *
 * <p>검색에 돈이 들기 전에 결제할 수 있는 상태인지 먼저 본다. 회차를 맡는 일은 {@link PriceWatchStore#advance}가 줄을 잠그고 한다.
 */
@Component
class PriceWatchRunner {
  private static final Logger log = LoggerFactory.getLogger(PriceWatchRunner.class);

  private final PriceWatchStore store;
  private final AutoPaymentStore autoPayments;
  private final AutoPaymentPolicy autoPaymentPolicy;
  private final AutoPaymentReservationService reservationService;
  private final CheckoutTripService checkoutTripService;
  private final SearchWatchService searchWatchService;
  private final Clock clock;
  private final AtomicBoolean running = new AtomicBoolean();

  PriceWatchRunner(
      PriceWatchStore store,
      AutoPaymentStore autoPayments,
      AutoPaymentPolicy autoPaymentPolicy,
      AutoPaymentReservationService reservationService,
      CheckoutTripService checkoutTripService,
      SearchWatchService searchWatchService,
      Clock clock) {
    this.store = store;
    this.autoPayments = autoPayments;
    this.autoPaymentPolicy = autoPaymentPolicy;
    this.reservationService = reservationService;
    this.checkoutTripService = checkoutTripService;
    this.searchWatchService = searchWatchService;
    this.clock = clock;
  }

  @Scheduled(
      initialDelayString = "${trupass.auto-payment.price-watch.check-interval:1m}",
      fixedRateString = "${trupass.auto-payment.price-watch.check-interval:1m}")
  void runDue() {
    // 가상 스레드 스케줄러는 앞 실행이 끝나지 않아도 다음을 시작한다.
    if (!running.compareAndSet(false, true)) {
      return;
    }
    try {
      for (Long id : store.due(PriceWatchStatus.SEARCHING)) {
        tryRun(id);
      }
      for (Long id : store.due(PriceWatchStatus.WATCHING)) {
        // 자리가 차면 실패시키지 않고 다음 주기로 미룬다. 넘지 않게 막는 일은 검색을 시작할 때 잠그고 한다.
        if (searchWatchService.full()) {
          break;
        }
        tryRun(id);
      }
    } finally {
      running.set(false);
    }
  }

  private void tryRun(Long priceWatchId) {
    try {
      run(priceWatchId);
    } catch (RuntimeException e) {
      log.error("price watch {} not handled", priceWatchId, e);
    }
  }

  /** 검색을 시작했으면 true. */
  boolean run(Long priceWatchId) {
    PriceWatch watch = store.find(priceWatchId).orElseThrow();
    if (watch.getStatus() == PriceWatchStatus.WATCHING && !watch.expired(clock.instant())) {
      Long userId = watch.getUserId();
      Optional<AutoPaymentReason> problem = problem(watch);
      if (problem.isPresent()) {
        store.fail(priceWatchId, problem.get());
        return false;
      }
      if (autoPayments.active(userId).isPresent()) {
        // 직접 켠 자동 결제가 끝날 때까지 미룬다.
        store.postpone(priceWatchId);
        return false;
      }
    }
    return store.advance(priceWatchId);
  }

  /** 기다려도 결제할 수 없는 까닭. */
  private Optional<AutoPaymentReason> problem(PriceWatch watch) {
    Long userId = watch.getUserId();
    if (!autoPaymentPolicy.openFor(userId)) {
      return Optional.of(AutoPaymentReason.FEATURE_OFF);
    }
    try {
      reservationService.requireReady(userId, Optional.empty());
    } catch (GeneralException e) {
      return Optional.of(AutoPaymentPreparer.reason(e.getErrorCode()));
    }
    return checkoutTripService.hasBookedBetween(
            userId, watch.getDepartureDate(), watch.getReturnDate())
        ? Optional.of(AutoPaymentReason.DATE_CONFLICT)
        : Optional.empty();
  }
}
