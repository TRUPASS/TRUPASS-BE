package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 기다리는 자동 결제를 주기({@code trupass.auto-payment.check-interval}, 기본 5초)마다 본다. 기한 안에 안내 메일을 보내지 못했거나
 * 기능을 끈 것은 결제하지 않고 끝낸다. 서버가 꺼졌다 켜져도 저장된 기한을 보고 이어 간다.
 *
 * <p>기능을 꺼도 돈다. 꺼진 뒤 남은 것을 끝내야 한다.
 */
@Component
class AutoPaymentWatcher {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentWatcher.class);

  private final AutoPaymentStore store;
  private final AutoPaymentPolicy policy;
  private final Clock clock;
  private final AtomicBoolean running = new AtomicBoolean();

  AutoPaymentWatcher(AutoPaymentStore store, AutoPaymentPolicy policy, Clock clock) {
    this.store = store;
    this.policy = policy;
    this.clock = clock;
  }

  @Scheduled(
      initialDelayString = "${trupass.auto-payment.check-interval:5s}",
      fixedRateString = "${trupass.auto-payment.check-interval:5s}")
  void watch() {
    // 가상 스레드 스케줄러는 앞 실행이 끝나지 않아도 다음을 시작한다.
    if (!running.compareAndSet(false, true)) {
      return;
    }
    try {
      for (AutoPayment payment : store.waiting()) {
        try {
          problem(payment, clock.instant())
              .ifPresent(reason -> store.skip(payment.getId(), reason));
        } catch (RuntimeException e) {
          log.error("auto payment {} not checked", payment.getId(), e);
        }
      }
    } finally {
      running.set(false);
    }
  }

  private Optional<AutoPaymentReason> problem(AutoPayment payment, Instant now) {
    if (!policy.openFor(payment.getUserId())) {
      return Optional.of(AutoPaymentReason.FEATURE_OFF);
    }
    Instant deadline = payment.getNoticeDeadlineAt();
    return payment.getStatus() == AutoPaymentStatus.PREPARING
            && deadline != null
            && !now.isBefore(deadline)
        ? Optional.of(AutoPaymentReason.NOTICE_NOT_SENT)
        : Optional.empty();
  }
}
