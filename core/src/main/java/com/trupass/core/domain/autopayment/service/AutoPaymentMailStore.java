package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.repository.AutoPaymentRepository;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 결제하지 못했다고 알리는 메일의 대기열. 짧은 트랜잭션만 열고 메일은 보내지 않는다. */
@Component
class AutoPaymentMailStore {
  /** 보내기 시작한 메일을 맡는 시간. 발송 서비스 호출 제한(30초)보다 길어야 한다. */
  static final Duration LEASE = Duration.ofMinutes(2);

  /** 실패한 뒤 다시 보내기까지 기다리는 시간. 모두 쓰면 포기한다. */
  static final List<Duration> BACKOFF =
      List.of(
          Duration.ofMinutes(1),
          Duration.ofMinutes(5),
          Duration.ofMinutes(30),
          Duration.ofHours(2));

  private static final int BATCH = 20;

  /** 맡은 메일. {@code attempt}가 그대로인 동안만 결과를 적을 수 있다. */
  record Claim(AutoPayment payment, int attempt) {}

  private final AutoPaymentRepository repository;
  private final Clock clock;

  AutoPaymentMailStore(AutoPaymentRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public List<Long> due() {
    return repository.findResultMailsDue(clock.instant(), Limit.of(BATCH));
  }

  /** 보낼 차례면 맡는다. 다른 실행자가 먼저 맡았거나 이미 끝났으면 비어 있다. */
  @Transactional
  public Optional<Claim> claim(Long autoPaymentId) {
    Instant now = clock.instant();
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElse(null);
    if (payment == null || !payment.resultMailDue(now)) {
      return Optional.empty();
    }
    if (payment.getResultMailAttempts() > BACKOFF.size()) {
      // 마지막 시도 중에 서버가 꺼졌다.
      payment.resultMailFailed(DocumentErrorCode.MAIL_UNAVAILABLE.getCode());
      return Optional.empty();
    }
    payment.resultMailAttempted(now.plus(LEASE));
    return Optional.of(new Claim(payment, payment.getResultMailAttempts()));
  }

  @Transactional
  public void sent(Claim claim) {
    owned(claim).ifPresent(AutoPayment::resultMailSent);
  }

  /**
   * 나중에 다시 보내게 하거나, 시도를 다 썼으면 포기한다.
   *
   * @return 포기했으면 true
   */
  @Transactional
  public boolean retryLater(Claim claim, String errorCode) {
    if (claim.attempt() > BACKOFF.size()) {
      failed(claim, errorCode);
      return true;
    }
    Instant next = clock.instant().plus(BACKOFF.get(claim.attempt() - 1));
    owned(claim).ifPresent(payment -> payment.resultMailRetryAt(next, errorCode));
    return false;
  }

  @Transactional
  public void failed(Claim claim, String errorCode) {
    owned(claim).ifPresent(payment -> payment.resultMailFailed(errorCode));
  }

  private Optional<AutoPayment> owned(Claim claim) {
    return repository
        .findByIdForUpdate(claim.payment().getId())
        .filter(payment -> payment.resultMailOwnedBy(claim.attempt()));
  }
}
