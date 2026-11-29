package com.trupass.core.domain.payment.repository;

import com.trupass.core.domain.payment.entity.PaymentCustomer;
import org.springframework.data.jpa.repository.JpaRepository;

/** 기본 키가 회원 ID다. */
public interface PaymentCustomerRepository extends JpaRepository<PaymentCustomer, Long> {}
