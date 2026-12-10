package com.trupass.core.domain.payment.repository;

import com.trupass.core.domain.payment.entity.PaymentMethod;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentMethodRepository extends JpaRepository<PaymentMethod, Long> {

  /** 내 카드 중 그 상태인 것을 최근 등록 순으로. */
  List<PaymentMethod> findAllByUserIdAndStatusOrderByIdDesc(
      Long userId, PaymentMethodStatus status);

  /** 내 결제수단 중 그 상태인 한 건. 남의 것이거나 상태가 다르면 비어 있다. */
  Optional<PaymentMethod> findByIdAndUserIdAndStatus(
      Long id, Long userId, PaymentMethodStatus status);

  /** 내 결제수단 한 건(삭제한 것 포함). 남의 것이면 비어 있다. */
  Optional<PaymentMethod> findByIdAndUserId(Long id, Long userId);
}
