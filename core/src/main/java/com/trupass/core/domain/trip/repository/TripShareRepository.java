package com.trupass.core.domain.trip.repository;

import com.trupass.core.domain.trip.entity.TripShare;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TripShareRepository extends Repository<TripShare, Long> {

  Optional<TripShare> findByCheckoutIdAndUserId(Long checkoutId, Long userId);

  Optional<TripShare> findByToken(String token);

  /** 링크를 만든다. 그 여행의 링크가 이미 있으면 아무것도 하지 않는다. */
  @Modifying
  @Query(
      nativeQuery = true,
      value =
          "INSERT INTO trip_shares (checkout_id, user_id, token, created_at)"
              + " VALUES (:checkoutId, :userId, :token, :now) ON CONFLICT (checkout_id) DO NOTHING")
  void create(
      @Param("checkoutId") Long checkoutId,
      @Param("userId") Long userId,
      @Param("token") String token,
      @Param("now") Instant now);

  @Modifying
  @Query("delete from TripShare s where s.checkoutId = :checkoutId and s.userId = :userId")
  void deleteOwned(@Param("checkoutId") Long checkoutId, @Param("userId") Long userId);

  @Modifying
  @Query("delete from TripShare s where s.userId = :userId")
  void deleteAllByUserId(@Param("userId") Long userId);
}
