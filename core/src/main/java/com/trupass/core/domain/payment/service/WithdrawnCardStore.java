package com.trupass.core.domain.payment.service;

import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.entity.PaymentCustomer;
import com.trupass.core.domain.payment.entity.PaymentMethod;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import com.trupass.core.domain.payment.repository.PaymentCustomerRepository;
import com.trupass.core.domain.payment.repository.PaymentMethodRepository;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴한 회원의 카드를 지우는 상태 기록. 짧은 트랜잭션만 열고, PG 호출은 {@link WithdrawnCardEraser}가 트랜잭션 밖에서 한다.
 *
 * <p>카드가 아니라 고객({@code payment_customers.withdrawn_at})에 탈퇴를 적는다. 탈퇴와 겹친 등록이 탈퇴 뒤에 카드를 저장해도 그 카드까지
 * 지운다.
 */
@Component
class WithdrawnCardStore {
  /** 지우기 시작한 카드를 맡는 시간. PG 호출 제한보다 길어야 한다. */
  static final Duration LEASE = Duration.ofMinutes(2);

  /** 진행 중인 주문이 카드를 쓰고 있을 때 다시 볼 때까지 기다리는 시간. */
  static final Duration IN_USE_WAIT = Duration.ofMinutes(5);

  /** 실패한 뒤 다시 지우기까지 기다리는 시간. 모두 쓰면 마지막 간격으로 계속한다(포기하면 토큰이 남는다). */
  static final List<Duration> BACKOFF =
      List.of(
          Duration.ofMinutes(1),
          Duration.ofMinutes(5),
          Duration.ofMinutes(30),
          Duration.ofHours(2),
          Duration.ofHours(6));

  private static final int BATCH = 20;

  /**
   * 맡은 카드.
   *
   * @param revoke PG에서 폐기할 토큰. 회원이 이미 삭제한 카드면 그때 폐기했으므로 null이다.
   */
  record Claim(
      Long paymentMethodId, PaymentClientReqDTO.@Nullable RevokeBillingKey revoke, int attempt) {}

  private final PaymentCustomerRepository customerRepository;
  private final PaymentMethodRepository paymentMethodRepository;
  private final Clock clock;

  WithdrawnCardStore(
      PaymentCustomerRepository customerRepository,
      PaymentMethodRepository paymentMethodRepository,
      Clock clock) {
    this.customerRepository = customerRepository;
    this.paymentMethodRepository = paymentMethodRepository;
    this.clock = clock;
  }

  /** 탈퇴 트랜잭션에 함께 적는다. PG가 멈춰 있어도 탈퇴는 끝난다. */
  @EventListener
  @Transactional
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    customerRepository.markWithdrawn(event.userId(), clock.instant());
  }

  @Transactional(readOnly = true)
  public List<Long> due() {
    return paymentMethodRepository.findEraseDue(clock.instant(), Limit.of(BATCH));
  }

  /** 지울 차례면 맡는다. 다른 실행자가 먼저 맡았거나 이미 지웠으면 비어 있다. */
  @Transactional
  public Optional<Claim> claim(Long paymentMethodId) {
    Instant now = clock.instant();
    PaymentMethod card = paymentMethodRepository.findByIdForUpdate(paymentMethodId).orElse(null);
    if (card == null || !card.isEraseDue(now)) {
      return Optional.empty();
    }
    card.startErase(now.plus(LEASE));
    PaymentClientReqDTO.RevokeBillingKey revoke = null;
    if (card.getStatus() == PaymentMethodStatus.ACTIVE) {
      String customerKey =
          customerRepository
              .findById(card.getUserId())
              .map(PaymentCustomer::getCustomerKey)
              .orElseThrow();
      revoke = new PaymentClientReqDTO.RevokeBillingKey(card.billingKeyForPg(), customerKey);
    }
    return Optional.of(new Claim(paymentMethodId, revoke, card.getEraseAttempts()));
  }

  /** 주문이 아직 쓰는 카드를 나중에 다시 본다. 실패로 세지 않는다. */
  @Transactional
  public void waitForUse(Long paymentMethodId) {
    Instant now = clock.instant();
    paymentMethodRepository
        .findByIdForUpdate(paymentMethodId)
        .filter(card -> card.isEraseDue(now))
        .ifPresent(card -> card.eraseAt(now.plus(IN_USE_WAIT)));
  }

  /** 카드 정보와 토큰을 비운다. 토큰을 폐기한 뒤라, 그사이 다른 실행자가 맡았어도 비운다. */
  @Transactional
  public void erased(Claim claim) {
    paymentMethodRepository
        .findByIdForUpdate(claim.paymentMethodId())
        .ifPresent(card -> card.erase(clock.instant()));
  }

  /**
   * 나중에 다시 지운다.
   *
   * @return 준비한 간격을 모두 썼으면 true(사람이 봐야 한다)
   */
  @Transactional
  public boolean retryLater(Claim claim) {
    int step = Math.min(claim.attempt(), BACKOFF.size()) - 1;
    Instant nextAt = clock.instant().plus(BACKOFF.get(step));
    paymentMethodRepository
        .findByIdForUpdate(claim.paymentMethodId())
        .filter(card -> card.getErasedAt() == null && card.getEraseAttempts() == claim.attempt())
        .ifPresent(card -> card.eraseAt(nextAt));
    return claim.attempt() >= BACKOFF.size();
  }
}
