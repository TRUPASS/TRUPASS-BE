package com.trupass.core.domain.reconciliation.repository;

import com.trupass.core.domain.reconciliation.entity.PaymentReconciliation;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.repository.Repository;

public interface PaymentReconciliationRepository extends Repository<PaymentReconciliation, Long> {

  PaymentReconciliation save(PaymentReconciliation reconciliation);

  boolean existsByProviderAndDay(String provider, LocalDate day);

  List<PaymentReconciliation> findByProviderAndDayBetween(
      String provider, LocalDate first, LocalDate last);
}
