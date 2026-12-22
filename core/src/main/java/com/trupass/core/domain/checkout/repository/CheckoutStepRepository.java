package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.CheckoutStep;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CheckoutStepRepository extends JpaRepository<CheckoutStep, Long> {
  List<CheckoutStep> findByCheckoutIdOrderBySeqAsc(Long checkoutId);
}
