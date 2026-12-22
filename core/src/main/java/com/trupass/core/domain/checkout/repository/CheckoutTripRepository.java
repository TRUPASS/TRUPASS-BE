package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CheckoutTripRepository extends JpaRepository<CheckoutTrip, Long> {

  /** 주문과 그 여행. */
  record Booked(Checkout checkout, CheckoutTrip trip) {}

  /** 예약이 끝난 주문: 완료됐거나, 완료된 뒤 결제가 밖에서 취소돼 확인 중인 주문(예약은 남아 있다). */
  String BOOKED =
      " from CheckoutTrip t join Checkout c on c.id = t.checkoutId where c.userId = :userId"
          + " and (c.status = :completed or (c.status = :review and c.failureCode = :outside))";

  @Query(
      "select new com.trupass.core.domain.checkout.repository.CheckoutTripRepository$Booked(c, t)"
          + BOOKED)
  List<Booked> findBooked(
      @Param("userId") Long userId,
      @Param("completed") CheckoutStatus completed,
      @Param("review") CheckoutStatus review,
      @Param("outside") String outside);

  @Query(
      "select new com.trupass.core.domain.checkout.repository.CheckoutTripRepository$Booked(c, t)"
          + BOOKED
          + " and c.id = :checkoutId")
  Optional<Booked> findBooked(
      @Param("userId") Long userId,
      @Param("checkoutId") Long checkoutId,
      @Param("completed") CheckoutStatus completed,
      @Param("review") CheckoutStatus review,
      @Param("outside") String outside);
}
