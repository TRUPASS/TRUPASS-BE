package com.trupass.core.domain.checkout.repository;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CheckoutRepository extends JpaRepository<Checkout, Long> {

  Optional<Checkout> findByIdAndUserId(Long id, Long userId);

  /**
   * 진행을 맡는다. 진행 중이고 아무도 잡고 있지 않을 때(또는 잡은 시간이 지났을 때)만 {@code leaseUntil}과 실행자 토큰({@code owner})으로 잡고
   * 1을 돌려준다. 동시에 여러 실행자가 와도 하나만 1을 받는다. 잡은 시간이 지난 lease를 넘겨받으면 토큰이 바뀌어, 이전 실행자의 기록이 펜싱에 걸린다.
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Checkout c set c.leaseUntil = :leaseUntil, c.leaseOwner = :owner"
          + " where c.id = :id and c.status in :running"
          + " and c.paymentProvider = :provider"
          + " and (c.leaseUntil is null or c.leaseUntil <= :now)")
  int claim(
      @Param("id") Long id,
      @Param("running") Collection<CheckoutStatus> running,
      @Param("now") Instant now,
      @Param("leaseUntil") Instant leaseUntil,
      @Param("owner") String owner,
      @Param("provider") String provider);

  /** 잡고 있는 진행을 늘린다(단계 하나가 끝날 때마다). 토큰이 다르면(넘겨받혔으면) 0. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Checkout c set c.leaseUntil = :leaseUntil where c.id = :id and c.leaseOwner = :owner")
  int extendLease(
      @Param("id") Long id, @Param("owner") String owner, @Param("leaseUntil") Instant leaseUntil);

  /** 진행을 놓는다(끝내지 못하고 멈출 때). 토큰이 다르면(넘겨받혔으면) 아무것도 하지 않는다. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update Checkout c set c.leaseUntil = null, c.leaseOwner = null"
          + " where c.id = :id and c.leaseOwner = :owner")
  int releaseLease(@Param("id") Long id, @Param("owner") String owner);

  /**
   * 주문 행을 {@code SELECT ... FOR UPDATE}로 잠근다. 상태를 기록하기 전에 토큰을 확인하는 데 쓴다. 잠근 동안 다른 실행자의 잡기(claim)가
   * 기다리므로, 확인과 기록 사이에 lease가 넘어가지 않는다. 트랜잭션 안에서만 쓸 수 있다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c from Checkout c where c.id = :id")
  Optional<Checkout> findByIdForUpdate(@Param("id") Long id);

  /** 승인한 주문을 잠근다(초안 → 진행 전환). 같은 초안을 두 번 승인해도 하나만 통과한다. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c from Checkout c where c.id = :id and c.userId = :userId")
  Optional<Checkout> findOwnedForUpdate(@Param("id") Long id, @Param("userId") Long userId);

  /** {@code since} 뒤에 승인한 주문 금액(취소해 돌려준 돈은 뺀다)의 합. 결제 권한 월 한도를 센다. 되돌려 끝난 주문과 초안은 세지 않는다. */
  @Query(
      "select coalesce(sum(c.totalAmount - coalesce(c.refundedAmount, 0)), 0) from Checkout c"
          + " where c.userId = :userId and c.status in :counted and c.approvedAt >= :since")
  long sumApprovedSince(
      @Param("userId") Long userId,
      @Param("counted") Collection<CheckoutStatus> counted,
      @Param("since") Instant since);

  /** 진행 중인데 아무도 잡고 있지 않은 주문(서버가 중간에 꺼진 경우). 지금 설정한 결제사의 주문만. */
  @Query(
      "select c.id from Checkout c where c.status in :running and c.paymentProvider = :provider"
          + " and (c.leaseUntil is null or c.leaseUntil <= :now) order by c.id")
  List<Long> findResumable(
      @Param("running") Collection<CheckoutStatus> running,
      @Param("now") Instant now,
      @Param("provider") String provider);

  /** 진행 중인데 지금 설정한 결제사가 아닌 주문 수. 설정을 되돌려야 이어 갈 수 있다. */
  long countByStatusInAndPaymentProviderNot(Collection<CheckoutStatus> statuses, String provider);

  /** 그 상태의 주문을 {@code after} 다음 번호부터(운영 알림). */
  List<Checkout> findByStatusAndIdGreaterThanOrderById(
      CheckoutStatus status, Long after, Limit limit);

  /** 그 상태로 {@code before} 뒤에 바뀐 적이 없는 주문을 {@code after} 다음 번호부터(운영 알림). */
  List<Checkout> findByStatusInAndUpdatedAtBeforeAndIdGreaterThanOrderById(
      Collection<CheckoutStatus> statuses, Instant before, Long after, Limit limit);

  /** 주문번호로 찾은 그 결제사의 주문(결제 대사). */
  List<Checkout> findByPublicIdInAndPaymentProvider(
      Collection<String> publicIds, String paymentProvider);

  List<Checkout> findByIdInAndPaymentProvider(Collection<Long> ids, String paymentProvider);

  /** 그 회원의 주문 중 그 상태인 것이 있는가. */
  boolean existsByUserIdAndStatusIn(Long userId, Collection<CheckoutStatus> statuses);

  /** 그 카드로 결제하는 주문 중 그 상태인 것이 있는가. */
  boolean existsByPaymentMethodIdAndStatusIn(
      Long paymentMethodId, Collection<CheckoutStatus> statuses);

  /** 주문번호로 찾아 잠근다(결제사 웹훅). */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c from Checkout c where c.publicId = :publicId")
  Optional<Checkout> findByPublicIdForUpdate(@Param("publicId") String publicId);

  /** 승인 기한이 {@code before}보다 앞선 초안을 오래된 것부터 지운다. 지금 누가 잠근 초안(승인하는 중)은 건너뛴다. 딸린 행은 DB가 함께 지운다. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      nativeQuery = true,
      value =
          "delete from checkouts where id in (select id from checkouts"
              + " where status = 'DRAFT' and expires_at < :before"
              + " order by expires_at limit :limit for update skip locked)")
  int deleteExpiredDrafts(@Param("before") Instant before, @Param("limit") int limit);

  /** 결제한 내 주문(결제 키를 받은 주문)과 결제됐는지 확인 중인 주문을 최근 순으로. */
  @Query(
      "select c from Checkout c where c.userId = :userId and c.id < :before"
          + " and (c.status = :review or exists (select 1 from CheckoutStep s"
          + " where s.checkoutId = c.id and s.type = :collect and s.externalId is not null))"
          + " order by c.id desc")
  List<Checkout> findPaid(
      @Param("userId") Long userId,
      @Param("before") long before,
      @Param("collect") CheckoutStepType collect,
      @Param("review") CheckoutStatus review,
      Limit limit);
}
