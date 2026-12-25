package com.trupass.core.domain.reconciliation.repository;

import com.trupass.core.domain.reconciliation.entity.PaymentDifference;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface PaymentDifferenceRepository extends Repository<PaymentDifference, Long> {

  PaymentDifference save(PaymentDifference difference);

  Optional<PaymentDifference> findByCheckoutId(Long checkoutId);

  /** 아직 풀리지 않은 차이를 본 지 오래된 것부터. */
  List<PaymentDifference> findByProviderAndResolvedAtIsNullOrderByCheckedAt(
      String provider, Limit limit);

  /** 찾은 뒤 다시 봐도 풀리지 않은 차이를 최근에 찾은 것부터(운영 알림). */
  @Query(
      "select d from PaymentDifference d where d.resolvedAt is null and d.checkedAt > d.foundAt"
          + " order by d.foundAt desc")
  List<PaymentDifference> findConfirmed(Limit limit);
}
