package com.trupass.core.domain.reconciliation.service;

import com.trupass.core.domain.reconciliation.entity.OrderAmounts;
import com.trupass.core.domain.reconciliation.entity.PaymentDifference;
import com.trupass.core.domain.reconciliation.entity.PaymentReconciliation;
import com.trupass.core.domain.reconciliation.repository.PaymentDifferenceRepository;
import com.trupass.core.domain.reconciliation.repository.PaymentReconciliationRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 대사 결과 기록. 짧은 트랜잭션만 열고, 결제사 호출은 {@link PaymentReconciler}가 트랜잭션 밖에서 한다. */
@Component
class PaymentReconciliationStore {

  /** 한 번에 다시 보는 차이의 수. */
  private static final int RECHECK_BATCH = 50;

  /** 아직 풀리지 않은 차이. */
  record Open(Long checkoutId, Set<String> paymentIds) {}

  private final PaymentReconciliationRepository reconciliationRepository;
  private final PaymentDifferenceRepository differenceRepository;
  private final Clock clock;

  PaymentReconciliationStore(
      PaymentReconciliationRepository reconciliationRepository,
      PaymentDifferenceRepository differenceRepository,
      Clock clock) {
    this.reconciliationRepository = reconciliationRepository;
    this.differenceRepository = differenceRepository;
    this.clock = clock;
  }

  /** {@code first}부터 {@code last}까지에서 아직 맞춰 보지 않은 날(오래된 날부터). */
  @Transactional(readOnly = true)
  public List<LocalDate> pendingDays(String provider, LocalDate first, LocalDate last) {
    Set<LocalDate> done =
        reconciliationRepository.findByProviderAndDayBetween(provider, first, last).stream()
            .map(PaymentReconciliation::getDay)
            .collect(Collectors.toSet());
    return first.datesUntil(last.plusDays(1)).filter(day -> !done.contains(day)).toList();
  }

  /**
   * 하루를 맞춰 본 결과를 적는다. 다른 서버가 그 날을 먼저 적었으면 아무것도 하지 않는다.
   *
   * @param differences 금액이 다른 주문
   */
  @Transactional
  public void dayChecked(
      String provider,
      LocalDate day,
      int checkedOrders,
      int unknownPayments,
      Map<Long, OrderAmounts> differences) {
    if (reconciliationRepository.existsByProviderAndDay(provider, day)) {
      return;
    }
    Instant now = clock.instant();
    reconciliationRepository.save(
        new PaymentReconciliation(
            provider, day, checkedOrders, unknownPayments, differences.size(), now));
    differences.forEach((checkoutId, amounts) -> {
      PaymentDifference known = differenceRepository.findByCheckoutId(checkoutId).orElse(null);
      if (known == null) {
        differenceRepository.save(new PaymentDifference(checkoutId, provider, day, amounts, now));
      } else {
        known.foundAgain(day, amounts, now);
      }
    });
  }

  @Transactional(readOnly = true)
  public List<Open> open(String provider) {
    return differenceRepository
        .findByProviderAndResolvedAtIsNullOrderByCheckedAt(provider, Limit.of(RECHECK_BATCH))
        .stream()
        .map(d -> new Open(d.getCheckoutId(), new TreeSet<>(d.getPaymentIds())))
        .toList();
  }

  /** 풀리지 않은 차이를 다시 본 결과를 적는다. */
  @Transactional
  public void rechecked(Long checkoutId, OrderAmounts amounts) {
    differenceRepository
        .findByCheckoutId(checkoutId)
        .filter(d -> d.getResolvedAt() == null)
        .ifPresent(d -> d.checked(amounts, clock.instant()));
  }
}
