package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.CheckoutItem;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CheckoutItemRepository extends JpaRepository<CheckoutItem, Long> {
  List<CheckoutItem> findByCheckoutIdOrderBySeqAsc(Long checkoutId);
}
