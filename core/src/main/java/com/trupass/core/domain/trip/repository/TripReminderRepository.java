package com.trupass.core.domain.trip.repository;

import com.trupass.core.domain.trip.entity.TripReminder;
import com.trupass.core.domain.trip.event.DepartureReminderEvent.Timing;
import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TripReminderRepository extends Repository<TripReminder, Long> {

  /**
   * 안내했다고 적는다. 이미 적혀 있으면 아무것도 하지 않는다.
   *
   * @return 새로 적었으면 1, 아니면 0
   */
  @Modifying
  @Query(
      nativeQuery = true,
      value =
          "INSERT INTO trip_reminders (checkout_id, timing, created_at)"
              + " VALUES (:checkoutId, :timing, :now) ON CONFLICT DO NOTHING")
  int markReminded(
      @Param("checkoutId") Long checkoutId,
      @Param("timing") String timing,
      @Param("now") Instant now);

  /** 그중 이미 안내한 주문. */
  @Query(
      "select r.checkoutId from TripReminder r"
          + " where r.checkoutId in :checkoutIds and r.timing = :timing")
  Set<Long> findReminded(
      @Param("checkoutIds") Collection<Long> checkoutIds, @Param("timing") Timing timing);
}
