package com.trupass.core.domain.reconciliation.service;

import com.trupass.core.domain.ops.service.OpsIssue;
import com.trupass.core.domain.ops.service.OpsIssue.Level;
import com.trupass.core.domain.ops.service.OpsIssueSource;
import com.trupass.core.domain.reconciliation.entity.PaymentDifference;
import com.trupass.core.domain.reconciliation.repository.PaymentDifferenceRepository;
import java.util.stream.Stream;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/** 결제사와 원장이 다른 주문. 취소하는 중이면 잠깐 다를 수 있어, 찾은 뒤 한 번 더 봐도 다른 것만 알린다. */
@Component
class PaymentDifferenceOpsIssues implements OpsIssueSource {
  private final PaymentDifferenceRepository repository;

  PaymentDifferenceOpsIssues(PaymentDifferenceRepository repository) {
    this.repository = repository;
  }

  @Override
  public Stream<OpsIssue> open() {
    return OpsIssueSource.readAll(
            after -> repository.findConfirmed(after, Limit.of(PAGE_SIZE)),
            PaymentDifference::getCheckoutId)
        .map(d ->
            OpsIssue.of(
                Level.MONEY,
                "payment-difference",
                d.getCheckoutId(),
                d.getFoundAt(),
                "결제사와 원장이 다름: 주문 %d, 결제사 결제 %,d · 환불 %,d, 원장 결제 %,d · 환불 %,d"
                    .formatted(
                        d.getCheckoutId(),
                        d.getPgPaid(),
                        d.getPgRefunded(),
                        d.getLedgerPaid(),
                        d.getLedgerRefunded())));
  }
}
