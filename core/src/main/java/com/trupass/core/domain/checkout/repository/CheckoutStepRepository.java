package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.CheckoutStep;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CheckoutStepRepository extends JpaRepository<CheckoutStep, Long> {
  List<CheckoutStep> findByCheckoutIdOrderBySeqAsc(Long checkoutId);

  /** 그 번호(예: 결제 키)를 받은 단계. */
  Optional<CheckoutStep> findFirstByTypeAndExternalId(CheckoutStepType type, String externalId);
}
