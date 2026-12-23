package com.trupass.core.domain.reconciliation.repository;

import com.trupass.core.domain.reconciliation.entity.PaymentDifference;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.repository.Repository;

public interface PaymentDifferenceRepository extends Repository<PaymentDifference, Long> {

  PaymentDifference save(PaymentDifference difference);

  Optional<PaymentDifference> findByCheckoutId(Long checkoutId);

  /** 아직 풀리지 않은 차이를 본 지 오래된 것부터. */
  List<PaymentDifference> findByProviderAndResolvedAtIsNullOrderByCheckedAt(
      String provider, Limit limit);
}
