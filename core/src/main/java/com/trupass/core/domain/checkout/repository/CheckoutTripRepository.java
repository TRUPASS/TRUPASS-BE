package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CheckoutTripRepository extends JpaRepository<CheckoutTrip, Long> {

  /** 주문과 그 여행. */
  record Booked(Checkout checkout, CheckoutTrip trip) {}

  /** 예약이 끝난 주문: 완료됐거나, 사용자가 취소했거나 취소하는 중이거나, 완료된 뒤 사람이 확인 중인 주문. */
  String BOOKED =
      " from CheckoutTrip t join Checkout c on c.id = t.checkoutId where c.userId = :userId"
          + " and (c.status in :booked or (c.status = :review and c.failureCode in :afterBooked))";

  @Query(
      "select new com.trupass.core.domain.checkout.repository.CheckoutTripRepository$Booked(c, t)"
          + BOOKED)
  List<Booked> findBooked(
      @Param("userId") Long userId,
      @Param("booked") Collection<CheckoutStatus> booked,
      @Param("review") CheckoutStatus review,
      @Param("afterBooked") Collection<String> afterBooked);

  @Query(
      "select new com.trupass.core.domain.checkout.repository.CheckoutTripRepository$Booked(c, t)"
          + BOOKED
          + " and c.id = :checkoutId")
  Optional<Booked> findBooked(
      @Param("userId") Long userId,
      @Param("checkoutId") Long checkoutId,
      @Param("booked") Collection<CheckoutStatus> booked,
      @Param("review") CheckoutStatus review,
      @Param("afterBooked") Collection<String> afterBooked);
}
