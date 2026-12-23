package com.trupass.core.domain.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** 사용자마다 하나인 PG 고객 키. 카드 등록창을 열 때 쓰고, 발급된 billing key가 이 키에 묶인다. */
@Entity
@Table(name = "payment_customers")
public class PaymentCustomer {
  static final String CUSTOMER_KEY_PREFIX = "tp_cus_";

  @Id
  @Column(name = "user_id")
  private Long userId;

  @Column(name = "customer_key", nullable = false, unique = true, length = 64)
  private String customerKey;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  /** 탈퇴한 시각. 있으면 이 고객의 카드를 모두 지운다. */
  @Column(name = "withdrawn_at")
  private Instant withdrawnAt;

  protected PaymentCustomer() {}

  private PaymentCustomer(Long userId, String customerKey, Instant now) {
    this.userId = userId;
    this.customerKey = customerKey;
    this.createdAt = now;
  }

  /** 새 고객 키를 만든다. 토스는 추측하기 어려운 값을 요구해서 회원 ID 대신 UUID를 쓴다. */
  public static PaymentCustomer create(Long userId, Instant now) {
    String customerKey = CUSTOMER_KEY_PREFIX + UUID.randomUUID().toString().replace("-", "");
    return new PaymentCustomer(userId, customerKey, now);
  }

  public Long getUserId() {
    return userId;
  }

  public String getCustomerKey() {
    return customerKey;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
