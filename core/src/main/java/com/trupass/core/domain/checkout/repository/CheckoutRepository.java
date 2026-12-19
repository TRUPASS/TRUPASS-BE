package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CheckoutRepository extends JpaRepository<Checkout, Long> {

  Optional<Checkout> findByIdAndUserId(Long id, Long userId);

  /**
   * 진행을 맡는다. 진행 중이고 아무도 잡고 있지 않을 때(또는 잡은 시간이 지났을 때)만 {@code leaseUntil}로 잡고 1을 돌려준다. 동시에 여러 실행자가 와도
   * 하나만 1을 받는다.
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Checkout c set c.leaseUntil = :leaseUntil"
          + " where c.id = :id and c.status in :running"
          + " and (c.leaseUntil is null or c.leaseUntil <= :now)")
  int claim(
      @Param("id") Long id,
      @Param("running") Collection<CheckoutStatus> running,
      @Param("now") Instant now,
      @Param("leaseUntil") Instant leaseUntil);

  /** 잡고 있는 진행을 늘린다(단계 하나가 끝날 때마다). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update Checkout c set c.leaseUntil = :leaseUntil where c.id = :id")
  int extendLease(@Param("id") Long id, @Param("leaseUntil") Instant leaseUntil);

  /** 진행을 놓는다(끝내지 못하고 멈출 때). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update Checkout c set c.leaseUntil = null where c.id = :id")
  int releaseLease(@Param("id") Long id);

  /** 진행 중인데 아무도 잡고 있지 않은 주문(서버가 중간에 꺼진 경우). */
  @Query(
      "select c.id from Checkout c where c.status in :running"
          + " and (c.leaseUntil is null or c.leaseUntil <= :now) order by c.id")
  List<Long> findResumable(
      @Param("running") Collection<CheckoutStatus> running, @Param("now") Instant now);
}
