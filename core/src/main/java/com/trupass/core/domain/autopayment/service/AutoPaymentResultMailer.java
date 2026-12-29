package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.service.AutoPaymentMailStore.Claim;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.document.service.AutoPaymentMailService;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.global.apiPayload.code.GeneralErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 결제하지 못한 자동 결제({@code SKIPPED} · {@code FAILED})를 메일로 알린다. 사용자가 멈춘 것은 알리지 않고, 예약이 확정된 것은 확정 메일이
 * 알린다.
 *
 * <p>발송 서비스가 받은 뒤 결과를 적기 전에 서버가 꺼지면 다시 보내므로, 드물게 같은 메일이 두 통 갈 수 있다(빠지는 것보다 낫다).
 */
@Component
class AutoPaymentResultMailer {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentResultMailer.class);

  private final AutoPaymentMailStore store;
  private final AutoPaymentMailService mailService;
  private final AutoPaymentPolicy policy;
  private final AtomicBoolean sending = new AtomicBoolean();

  AutoPaymentResultMailer(
      AutoPaymentMailStore store, AutoPaymentMailService mailService, AutoPaymentPolicy policy) {
    this.store = store;
    this.mailService = mailService;
    this.policy = policy;
  }

  @Scheduled(
      initialDelayString = "${trupass.auto-payment.result-mail-interval:10s}",
      fixedRateString = "${trupass.auto-payment.result-mail-interval:10s}")
  void sendDue() {
    // 가상 스레드 스케줄러는 앞 실행이 끝나지 않아도 다음을 시작한다.
    if (!policy.mailReady() || !sending.compareAndSet(false, true)) {
      return;
    }
    try {
      for (Long id : store.due()) {
        try {
          store.claim(id).ifPresent(this::send);
        } catch (RuntimeException e) {
          log.error("auto payment {} result mail not handled", id, e);
        }
      }
    } finally {
      sending.set(false);
    }
  }

  private void send(Claim claim) {
    try {
      mailService.sendNotPaid(claim.payment().getUserId(), notPaid(claim.payment()));
      store.sent(claim);
    } catch (GeneralException e) {
      if (e.getErrorCode() == DocumentErrorCode.MAIL_REJECTED
          || e.getErrorCode() == UserErrorCode.WITHDRAWN_USER) {
        store.failed(claim, e.getErrorCode().getCode());
        log.warn(
            "auto payment {} result mail not sent: {}",
            claim.payment().getId(),
            e.getErrorCode().getCode());
      } else {
        retry(claim, e.getErrorCode().getCode());
      }
    } catch (RuntimeException e) {
      log.error("auto payment {} result mail could not be made", claim.payment().getId(), e);
      retry(claim, GeneralErrorCode.INTERNAL_SERVER_ERROR.getCode());
    }
  }

  private void retry(Claim claim, String errorCode) {
    if (store.retryLater(claim, errorCode)) {
      log.error(
          "auto payment {} result mail failed, no more retries: {}",
          claim.payment().getId(),
          errorCode);
    }
  }

  private static AutoPaymentMailService.NotPaid notPaid(AutoPayment payment) {
    return new AutoPaymentMailService.NotPaid(
        payment.getSearchId(),
        payment.getSearchVersionNo(),
        payment.getCheckoutId(),
        payment.getOrderName(),
        payment.getAmount(),
        payment.getCurrency(),
        sentence(payment.getReason()),
        switch (payment.getCharge()) {
          case REFUNDED -> AutoPaymentMailService.Money.REFUNDED;
          case UNDER_REVIEW -> AutoPaymentMailService.Money.UNDER_REVIEW;
          case NONE -> AutoPaymentMailService.Money.NOT_CHARGED;
          case PENDING, PAID ->
              throw new IllegalStateException(
                  "auto payment " + payment.getId() + " is " + payment.getCharge());
        },
        payment.getReason() != AutoPaymentReason.SEARCH_FAILED);
  }

  static String sentence(AutoPaymentReason reason) {
    return switch (reason) {
      case SEARCH_FAILED -> "검색을 끝내지 못했습니다.";
      case TRAVELER_COUNT_MISMATCH -> "검색한 인원과 고른 여행자 수가 다릅니다.";
      case TRAVELER_CHANGED -> "고른 여행자나 여권 정보가 지워졌습니다.";
      case PASSPORT_EXPIRES -> "여행이 끝나기 전에 만료되는 여권이 있습니다.";
      case OVER_BUDGET -> "확정 금액이 적어 주신 예산을 넘습니다.";
      case TERMS_NOT_SIGNED -> "서명하신 조건과 결제할 내용이 맞는지 확인하지 못했습니다.";
      case NIGHT_NOT_AGREED -> "밤에 결제하는 데 동의하지 않으셨습니다.";
      case OVER_MAX_AMOUNT -> "확정 금액이 정해 두신 최대 금액을 넘습니다.";
      case OVER_TARGET -> "확정 금액이 정해 두신 목표가를 넘습니다.";
      case OVER_PAYMENT_LIMIT -> "확정 금액이 결제 권한의 1회 한도를 넘습니다.";
      case OVER_MONTHLY_LIMIT -> "확정 금액이 결제 권한의 남은 월 한도를 넘습니다.";
      case MANDATE_UNAVAILABLE -> "결제 권한이 폐기되거나 만료됐거나, 자동 결제를 허락하지 않습니다.";
      case CARD_UNAVAILABLE -> "결제할 카드를 쓸 수 없습니다.";
      case DATE_CONFLICT -> "같은 날짜에 이미 확정된 여행이 있습니다.";
      case QUOTE_FAILED -> "항공사나 숙소에서 확정 금액을 받지 못했습니다.";
      case QUOTE_TOO_SHORT -> "확정 금액의 유효시간이 너무 짧습니다.";
      case QUOTE_EXPIRED -> "확정 금액의 유효시간이 지났습니다.";
      case NOTICE_NOT_SENT -> "조합 안내 메일을 제때 보내지 못했습니다.";
      case FEATURE_OFF -> "지금은 자동 결제를 할 수 없습니다.";
      case OTHER_PAYMENT_RUNNING -> "다른 주문을 결제하는 중이었습니다.";
      case CARD_DECLINED -> "카드 결제가 승인되지 않았습니다.";
      case BOOKING_FAILED -> "항공이나 숙소를 예약하지 못했습니다.";
      case UNDER_REVIEW -> "결제나 예약을 자동으로 끝내지 못했습니다.";
      case PAYMENT_FAILED -> "결제를 끝내지 못했습니다.";
      case USER,
          MAIL_LINK,
          SEARCH_CANCELED,
          COMBINATION_CHANGED,
          REVISION_REQUESTED,
          DIRECT_PAYMENT,
          WITHDRAWN ->
          throw new IllegalArgumentException("cancelled by the user: " + reason);
    };
  }
}
