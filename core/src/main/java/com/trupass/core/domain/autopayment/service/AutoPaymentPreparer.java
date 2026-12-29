package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.event.AutoPaymentReadyEvent;
import com.trupass.core.domain.checkout.dto.CheckoutResDTO;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.service.CheckoutDraftService;
import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.service.MandateAuthorizationService;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.traveler.exception.TravelerErrorCode;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 검색이 끝나면 1순위 조합으로 주문 초안(판매자 견적)을 만들고 결제해도 되는지 확인한 뒤 조합 안내 메일을 보낸다. 하나라도 맞지 않으면 까닭을 남기고 결제하지 않는다.
 *
 * <p>견적과 메일은 외부 호출이라 검색 결과가 커밋된 뒤 가상 스레드에서 한다. 하던 중에 서버가 꺼지면 이어서 하지 않는다. 안내 메일 기한이 지나면 {@link
 * AutoPaymentWatcher}가 끝낸다.
 */
@Component
class AutoPaymentPreparer implements DisposableBean {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentPreparer.class);

  /** 결제 권한 · 카드 · 여행자 문제. 여기에 없는 오류는 견적을 받지 못한 것으로 본다. */
  private static final Map<BaseErrorCode, AutoPaymentReason> REASONS =
      Map.ofEntries(
          Map.entry(
              CheckoutErrorCode.TRAVELER_COUNT_MISMATCH, AutoPaymentReason.TRAVELER_COUNT_MISMATCH),
          Map.entry(TravelerErrorCode.TRAVELER_NOT_FOUND, AutoPaymentReason.TRAVELER_CHANGED),
          Map.entry(CheckoutErrorCode.PASSPORT_REQUIRED, AutoPaymentReason.TRAVELER_CHANGED),
          Map.entry(
              CheckoutErrorCode.PASSPORT_EXPIRES_DURING_TRIP, AutoPaymentReason.PASSPORT_EXPIRES),
          Map.entry(
              MandateErrorCode.PER_PAYMENT_LIMIT_EXCEEDED, AutoPaymentReason.OVER_PAYMENT_LIMIT),
          Map.entry(MandateErrorCode.MONTHLY_LIMIT_EXCEEDED, AutoPaymentReason.OVER_MONTHLY_LIMIT),
          Map.entry(MandateErrorCode.NO_USABLE_MANDATE, AutoPaymentReason.MANDATE_UNAVAILABLE),
          Map.entry(
              MandateErrorCode.AUTO_PAYMENT_NOT_ALLOWED, AutoPaymentReason.MANDATE_UNAVAILABLE),
          Map.entry(MandateErrorCode.CATEGORY_NOT_ALLOWED, AutoPaymentReason.MANDATE_UNAVAILABLE),
          Map.entry(MandateErrorCode.CURRENCY_NOT_SUPPORTED, AutoPaymentReason.MANDATE_UNAVAILABLE),
          Map.entry(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND, AutoPaymentReason.CARD_UNAVAILABLE),
          Map.entry(
              CheckoutErrorCode.PAYMENT_CANCEL_UNSUPPORTED, AutoPaymentReason.CARD_UNAVAILABLE));

  static AutoPaymentReason reason(BaseErrorCode error) {
    return REASONS.getOrDefault(error, AutoPaymentReason.QUOTE_FAILED);
  }

  private final AutoPaymentStore store;
  private final AutoPaymentPolicy policy;
  private final MandateAuthorizationService mandateAuthorizationService;
  private final SearchQueryService searchQueryService;
  private final CheckoutTripService checkoutTripService;
  private final CheckoutDraftService checkoutDraftService;
  private final AutoPaymentNoticeSender noticeSender;
  private final Clock clock;
  private final SimpleAsyncTaskExecutor executor;

  AutoPaymentPreparer(
      AutoPaymentStore store,
      AutoPaymentPolicy policy,
      MandateAuthorizationService mandateAuthorizationService,
      SearchQueryService searchQueryService,
      CheckoutTripService checkoutTripService,
      CheckoutDraftService checkoutDraftService,
      AutoPaymentNoticeSender noticeSender,
      Clock clock) {
    this.store = store;
    this.policy = policy;
    this.mandateAuthorizationService = mandateAuthorizationService;
    this.searchQueryService = searchQueryService;
    this.checkoutTripService = checkoutTripService;
    this.checkoutDraftService = checkoutDraftService;
    this.noticeSender = noticeSender;
    this.clock = clock;
    this.executor = new SimpleAsyncTaskExecutor("auto-payment-");
    this.executor.setVirtualThreads(true);
    this.executor.setTaskTerminationTimeout(30_000);
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onReady(AutoPaymentReadyEvent event) {
    try {
      executor.execute(() -> prepare(event.autoPaymentId()));
    } catch (TaskRejectedException e) {
      // 서버가 꺼지는 중이다. 기한이 지나면 AutoPaymentWatcher가 끝낸다.
      log.warn("auto payment {} not prepared: shutting down", event.autoPaymentId());
    }
  }

  void prepare(Long autoPaymentId) {
    AutoPayment payment = store.preparing(autoPaymentId).orElse(null);
    if (payment == null) {
      return;
    }
    Optional<AutoPaymentReason> problem;
    try {
      problem = quote(payment);
    } catch (GeneralException e) {
      problem = Optional.of(reason(e.getErrorCode()));
      log.info("auto payment {} not quoted: {}", autoPaymentId, e.getErrorCode().getCode());
    } catch (RuntimeException e) {
      problem = Optional.of(AutoPaymentReason.QUOTE_FAILED);
      log.error("auto payment {} failed unexpectedly while quoting", autoPaymentId, e);
    }
    problem.ifPresent(reason -> store.skip(autoPaymentId, reason));
  }

  /** 견적을 받아 적고 안내 메일을 보낸다. 결제하면 안 되는 까닭이 있으면 돌려준다. */
  private Optional<AutoPaymentReason> quote(AutoPayment payment) {
    Long userId = payment.getUserId();
    Long searchId = payment.getSearchId();
    int versionNo = payment.getSearchVersionNo();
    if (!policy.openFor(userId)) {
      return Optional.of(AutoPaymentReason.FEATURE_OFF);
    }
    mandateAuthorizationService.requireAutoAfterNotice(
        userId, AutoPaymentReservationService.CATEGORIES, clock.instant());
    // 판매자에게 묻기 전에 날짜부터 본다.
    SelectedTrip trip = searchQueryService.selectedTrip(userId, searchId, versionNo);
    if (checkoutTripService.hasBookedBetween(userId, trip.startsOn(), trip.endsOn())) {
      return Optional.of(AutoPaymentReason.DATE_CONFLICT);
    }

    CheckoutResDTO.CheckoutDraft draft =
        checkoutDraftService.createForAutoPayment(
            userId,
            searchId,
            versionNo,
            payment.getTravelerIds(),
            payment.getPersonalInfoAgreedAt());
    if (!store.quoted(payment.getId(), quote(draft))) {
      return Optional.empty();
    }
    // 결제하지 않더라도 확정 금액은 남겨, 얼마라서 넘었는지 보여 준다.
    if (payment.getMaxAmount() != null && draft.totalAmount() > payment.getMaxAmount()) {
      return Optional.of(
          payment.getPriceWatchId() == null
              ? AutoPaymentReason.OVER_PAYMENT_LIMIT
              : AutoPaymentReason.OVER_TARGET);
    }
    if (searchQueryService
        .budget(userId, searchId, versionNo)
        .filter(budget -> draft.totalAmount() > budget)
        .isPresent()) {
      return Optional.of(AutoPaymentReason.OVER_BUDGET);
    }
    // 견적을 적을 때까지 조합을 바꾸지 않았으므로(바꾸면 멈춘다) 앞에서 읽은 여행이 견적을 받은 여행이다.
    return noticeSender.send(payment, trip, draft);
  }

  static long searchedAmount(CheckoutResDTO.CheckoutDraft draft) {
    return draft.items().stream().mapToLong(CheckoutResDTO.CheckoutDraftItem::searchedAmount).sum();
  }

  private static AutoPayment.Quote quote(CheckoutResDTO.CheckoutDraft draft) {
    return new AutoPayment.Quote(
        draft.checkoutId(),
        draft.orderName(),
        draft.totalAmount(),
        searchedAmount(draft),
        draft.currency(),
        draft.card().cardCompany(),
        draft.card().cardLast4(),
        draft.expiresAt());
  }

  @Override
  public void destroy() {
    executor.close();
  }
}
