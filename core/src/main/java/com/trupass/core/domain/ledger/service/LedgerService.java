package com.trupass.core.domain.ledger.service;

import com.trupass.core.domain.ledger.entity.LedgerEntry;
import com.trupass.core.domain.ledger.entity.enums.LedgerAccount;
import com.trupass.core.domain.ledger.entity.enums.LedgerEntryType;
import com.trupass.core.domain.ledger.repository.LedgerEntryRepository;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 원장 기록과 잔액. 돈을 움직인 쪽(주문)이 상태를 적는 트랜잭션 안에서 함께 적는다. 그래서 단계는 성공인데 원장에 없거나 그 반대인 경우가 생기지 않는다. */
@Service
public class LedgerService {
  private static final List<LedgerEntryType> CUSTOMER_TYPES =
      List.of(LedgerEntryType.CUSTOMER_PAYMENT, LedgerEntryType.CUSTOMER_REFUND);

  private final LedgerEntryRepository repository;

  public LedgerService(LedgerEntryRepository repository) {
    this.repository = repository;
  }

  /**
   * 돈의 움직임 한 번을 적는다. 같은 키로 다시 부르면 아무것도 하지 않는다(재개 · 재시도).
   *
   * @param merchantId 판매자. 사용자 결제 · 환불은 {@link IdempotencyKey#PLATFORM}
   * @throws IllegalStateException 같은 키로 금액이나 종류가 다른 기록이 이미 있으면. 돈의 기록이 어긋난 것이라 조용히 넘기지 않는다
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      IdempotencyKey key,
      Long checkoutId,
      LedgerEntryType type,
      String merchantId,
      Money amount,
      @Nullable String externalId,
      Instant occurredAt) {
    LedgerEntry existing = repository.findByEntryKey(key.value()).orElse(null);
    if (existing != null) {
      if (!existing.sameMovement(checkoutId, type, amount)) {
        throw new IllegalStateException("ledger entry conflict: key=" + key.value());
      }
      return;
    }
    repository.save(
        new LedgerEntry(key.value(), checkoutId, type, merchantId, amount, externalId, occurredAt));
  }

  /** 그 주문으로 사용자에게서 맡아 둔 돈. 주문이 끝나면 0이어야 한다. 음수면 받은 것보다 많이 내보냈다. */
  @Transactional(readOnly = true)
  public long customerDeposit(Long checkoutId) {
    return repository.creditBalance(checkoutId, LedgerAccount.CUSTOMER_DEPOSIT);
  }

  /** 그 주문으로 사용자에게 돌려준 돈의 합. */
  @Transactional(readOnly = true)
  public long customerRefunded(Long checkoutId) {
    return repository.sumByType(checkoutId, LedgerEntryType.CUSTOMER_REFUND);
  }

  /**
   * 그 주문으로 사용자가 낸 돈과 돌려받은 돈.
   *
   * @param paidAt 결제한 시각. 결제가 없으면 null
   * @param refundedAt 마지막으로 돌려준 시각. 없으면 null
   */
  public record CustomerTotals(
      long paid, @Nullable Instant paidAt, long refunded, @Nullable Instant refundedAt) {}

  /** {@code from}부터 {@code to} 전까지 사용자 결제나 환불을 적은 주문. */
  @Transactional(readOnly = true)
  public List<Long> customerMovedBetween(Instant from, Instant to) {
    return repository.checkoutIdsBetween(CUSTOMER_TYPES, from, to);
  }

  /** 그 주문의 사용자 결제 · 환불에 적힌 결제 키. */
  @Transactional(readOnly = true)
  public List<String> customerPaymentIds(Long checkoutId) {
    return repository.externalIds(checkoutId, CUSTOMER_TYPES);
  }

  /** 주문마다 사용자가 낸 돈과 돌려받은 돈. 원장에 없는 주문은 빠진다. */
  @Transactional(readOnly = true)
  public Map<Long, CustomerTotals> customerTotals(Collection<Long> checkoutIds) {
    if (checkoutIds.isEmpty()) {
      return Map.of();
    }
    Map<Long, CustomerTotals> totals = new HashMap<>();
    for (LedgerEntryRepository.TypeTotal t : repository.totals(checkoutIds, CUSTOMER_TYPES)) {
      CustomerTotals before =
          totals.getOrDefault(t.checkoutId(), new CustomerTotals(0, null, 0, null));
      totals.put(
          t.checkoutId(),
          t.type() == LedgerEntryType.CUSTOMER_PAYMENT
              ? new CustomerTotals(t.amount(), t.lastAt(), before.refunded(), before.refundedAt())
              : new CustomerTotals(before.paid(), before.paidAt(), t.amount(), t.lastAt()));
    }
    return totals;
  }
}
