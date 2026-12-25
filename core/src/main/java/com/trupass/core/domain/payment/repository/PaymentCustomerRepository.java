package com.trupass.core.domain.payment.repository;

import com.trupass.core.domain.payment.entity.PaymentCustomer;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** 기본 키가 회원 ID다. */
public interface PaymentCustomerRepository extends JpaRepository<PaymentCustomer, Long> {

  /** 고객 키가 없을 때만 넣는다. 같은 사용자의 요청이 동시에 와도 고객 키는 하나만 남는다. */
  @Transactional
  @Modifying
  @Query(
      value =
          """
          INSERT INTO payment_customers (user_id, customer_key, created_at)
          VALUES (:userId, :customerKey, :createdAt)
          ON CONFLICT (user_id) DO NOTHING
          """,
      nativeQuery = true)
  void insertIfAbsent(Long userId, String customerKey, Instant createdAt);

  /** 탈퇴한 고객으로 표시한다. 고객 키가 없으면(카드를 등록하려 한 적이 없으면) 아무것도 하지 않는다. */
  @Modifying
  @Query("update PaymentCustomer c set c.withdrawnAt = :now where c.userId = :userId")
  void markWithdrawn(Long userId, Instant now);
}
