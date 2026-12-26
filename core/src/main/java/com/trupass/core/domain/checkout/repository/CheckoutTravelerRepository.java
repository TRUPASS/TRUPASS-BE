package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.CheckoutTraveler;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CheckoutTravelerRepository extends JpaRepository<CheckoutTraveler, Long> {

  /** 여행자 이름. 여권 정보를 읽지 않는다. */
  record Name(@Nullable String nameKo, String familyName, String givenName) {}

  List<CheckoutTraveler> findByCheckoutIdOrderBySeqAsc(Long checkoutId);

  @Query(
      "select new com.trupass.core.domain.checkout.repository.CheckoutTravelerRepository$Name("
          + "t.nameKo, t.familyName, t.givenName)"
          + " from CheckoutTraveler t where t.checkoutId = :checkoutId order by t.seq")
  List<Name> findNames(@Param("checkoutId") Long checkoutId);

  boolean existsByCheckoutIdAndPassportExpiresOnBefore(Long checkoutId, LocalDate day);

  /**
   * 탈퇴한 회원들의 진행 중이 아닌 주문에서 여권 세 칸을 지운다. 이름 · 생년월일은 거래 기록으로 남는다.
   *
   * @return 지운 여행자 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update CheckoutTraveler t set t.passportNumber = null, t.passportExpiresOn = null,"
          + " t.passportIssuingCountry = null"
          + " where t.passportNumber is not null"
          + " and t.checkoutId in (select c.id from Checkout c where c.userId in :userIds"
          + " and c.status not in :running)")
  int clearPassportsOfUsers(
      @Param("userIds") Collection<Long> userIds,
      @Param("running") Collection<CheckoutStatus> running);
}
