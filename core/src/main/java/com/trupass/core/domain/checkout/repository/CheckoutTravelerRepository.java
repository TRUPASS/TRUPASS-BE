package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.CheckoutTraveler;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CheckoutTravelerRepository extends JpaRepository<CheckoutTraveler, Long> {

  List<CheckoutTraveler> findByCheckoutIdOrderBySeqAsc(Long checkoutId);

  /** 회원이 탈퇴하면 진행 중이 아닌 주문의 여권 세 칸을 지운다. 이름 · 생년월일은 거래 기록으로 남는다. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update CheckoutTraveler t set t.passportNumber = null, t.passportExpiresOn = null,"
          + " t.passportIssuingCountry = null"
          + " where t.checkoutId in (select c.id from Checkout c where c.userId = :userId"
          + " and c.status not in :running)")
  int clearPassportsOfUser(
      @Param("userId") Long userId, @Param("running") Collection<CheckoutStatus> running);
}
