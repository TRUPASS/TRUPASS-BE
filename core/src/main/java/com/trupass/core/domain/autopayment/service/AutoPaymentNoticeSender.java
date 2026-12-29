package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.checkout.dto.CheckoutResDTO;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.document.service.AutoPaymentMailService;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 조합 안내 메일을 보내고 결제할 때까지 세기 시작한다. 보내지 못하면 기한까지 다시 보낸다.
 *
 * <p>토큰 해시를 먼저 적고 보낸다. 보낸 뒤 적기 전에 서버가 꺼지면 세지 않으므로 결제하지 않는다. 그 메일의 링크는 살아 있어 결제하지 않고 끝났다고 알려 준다.
 */
@Component
class AutoPaymentNoticeSender {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentNoticeSender.class);

  private final AutoPaymentStore store;
  private final AutoPaymentMailService mailService;
  private final Clock clock;
  private final Duration retryInterval;

  AutoPaymentNoticeSender(
      AutoPaymentStore store,
      AutoPaymentMailService mailService,
      Clock clock,
      @Value("${trupass.auto-payment.mail-retry-interval:10s}") Duration retryInterval) {
    this.store = store;
    this.mailService = mailService;
    this.clock = clock;
    this.retryInterval = retryInterval;
  }

  /**
   * 보낼 때까지 부른 스레드를 붙잡는다. 던지지 않는다.
   *
   * @return 결제하면 안 되는 까닭. 보냈거나, 그사이 멈췄거나, 서버가 꺼지는 중이면 비어 있다
   */
  Optional<AutoPaymentReason> send(
      AutoPayment payment, SelectedTrip trip, CheckoutResDTO.CheckoutDraft draft) {
    Long id = payment.getId();
    CancelToken token = CancelToken.issue();
    AutoPaymentMailService.Notice notice =
        new AutoPaymentMailService.Notice(
            payment.getSearchId(),
            payment.getSearchVersionNo(),
            trip,
            draft.totalAmount(),
            draft.priceChanged() ? AutoPaymentPreparer.searchedAmount(draft) : null,
            draft.currency(),
            draft.card().cardCompany(),
            draft.card().cardLast4(),
            token.value(),
            payment.getWaitMinutes());
    try {
      Instant deadline = store.issueCancelToken(id, token.hash()).orElse(null);
      while (deadline != null) {
        Instant now = clock.instant();
        if (!now.isBefore(deadline)) {
          return Optional.of(AutoPaymentReason.NOTICE_NOT_SENT);
        }
        if (AutoPaymentPolicy.quoteTooShort(draft.expiresAt(), now, payment.getWait())) {
          return Optional.of(AutoPaymentReason.QUOTE_TOO_SHORT);
        }
        if (store.nightBlocked(
            payment, now.plus(payment.getWait()).plus(AutoPaymentPolicy.QUOTE_MARGIN))) {
          return Optional.of(AutoPaymentReason.NIGHT_NOT_AGREED);
        }
        if (trySend(payment, notice)) {
          store.noticeSent(id);
          return Optional.empty();
        }
        Thread.sleep(retryInterval);
        if (store.preparing(id).isEmpty()) {
          return Optional.empty();
        }
      }
      return Optional.empty();
    } catch (GeneralException e) {
      log.warn("auto payment {} notice not sent: {}", id, e.getErrorCode().getCode());
      return Optional.of(AutoPaymentReason.NOTICE_NOT_SENT);
    } catch (InterruptedException e) {
      // 서버가 꺼지는 중이다. 기한이 지나면 AutoPaymentWatcher가 끝낸다.
      Thread.currentThread().interrupt();
      return Optional.empty();
    } catch (RuntimeException e) {
      log.error("auto payment {} failed unexpectedly while sending the notice", id, e);
      return Optional.of(AutoPaymentReason.NOTICE_NOT_SENT);
    }
  }

  /** 다시 보내도 소용없는 오류(메일을 거절당했거나 탈퇴한 회원)는 던지고, 나머지는 false를 돌려준다. */
  private boolean trySend(AutoPayment payment, AutoPaymentMailService.Notice notice) {
    try {
      mailService.sendNotice(payment.getUserId(), notice);
      return true;
    } catch (GeneralException e) {
      if (e.getErrorCode() == DocumentErrorCode.MAIL_REJECTED
          || e.getErrorCode() == UserErrorCode.WITHDRAWN_USER) {
        throw e;
      }
      log.warn(
          "auto payment {} notice failed, will retry: {}",
          payment.getId(),
          e.getErrorCode().getCode());
      return false;
    }
  }
}
