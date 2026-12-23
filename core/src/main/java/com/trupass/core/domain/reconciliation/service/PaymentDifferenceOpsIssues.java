package com.trupass.core.domain.reconciliation.service;

import com.trupass.core.domain.ops.service.OpsIssue;
import com.trupass.core.domain.ops.service.OpsIssueSource;
import com.trupass.core.domain.reconciliation.repository.PaymentDifferenceRepository;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 결제사와 원장이 다른 주문. 취소하는 중이면 잠깐 다를 수 있어, 찾은 뒤 한 번 더 봐도 다른 것만 알린다. */
@Component
class PaymentDifferenceOpsIssues implements OpsIssueSource {
  private final PaymentDifferenceRepository repository;

  PaymentDifferenceOpsIssues(PaymentDifferenceRepository repository) {
    this.repository = repository;
  }

  @Override
  @Transactional(readOnly = true)
  public List<OpsIssue> open() {
    return repository.findConfirmed(Limit.of(LIMIT)).stream()
        .map(d ->
            OpsIssue.of(
                "payment-difference",
                d.getCheckoutId(),
                d.getFoundAt(),
                "결제사와 원장이 다름: 주문 %d, 결제사 결제 %,d · 환불 %,d, 원장 결제 %,d · 환불 %,d"
                    .formatted(
                        d.getCheckoutId(),
                        d.getPgPaid(),
                        d.getPgRefunded(),
                        d.getLedgerPaid(),
                        d.getLedgerRefunded())))
        .toList();
  }
}
