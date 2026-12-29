package com.trupass.core.domain.autopayment.repository;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentStatus;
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

public interface AutoPaymentRepository extends JpaRepository<AutoPayment, Long> {

  Optional<AutoPayment> findBySearchIdAndSearchVersionNo(Long searchId, int searchVersionNo);

  /** 그 상태의 자동 결제. 한 사람에 하나뿐인 상태들로만 부른다. */
  Optional<AutoPayment> findByUserIdAndStatusIn(
      Long userId, Collection<AutoPaymentStatus> statuses);

  List<AutoPayment> findByStatusInOrderById(Collection<AutoPaymentStatus> statuses);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from AutoPayment a where a.id = :id")
  Optional<AutoPayment> findByIdForUpdate(@Param("id") Long id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select a from AutoPayment a where a.searchId = :searchId"
          + " and a.searchVersionNo = :versionNo")
  Optional<AutoPayment> findBySearchForUpdate(
      @Param("searchId") Long searchId, @Param("versionNo") int versionNo);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from AutoPayment a where a.searchId = :searchId and a.status in :statuses")
  List<AutoPayment> findBySearchIdForUpdate(
      @Param("searchId") Long searchId, @Param("statuses") Collection<AutoPaymentStatus> statuses);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from AutoPayment a where a.userId = :userId and a.status in :statuses")
  Optional<AutoPayment> findByUserIdForUpdate(
      @Param("userId") Long userId, @Param("statuses") Collection<AutoPaymentStatus> statuses);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from AutoPayment a where a.cancelTokenHash = :hash")
  Optional<AutoPayment> findByCancelTokenHashForUpdate(@Param("hash") String hash);

  @Query(
      "select a from AutoPayment a where a.status = :status and a.scheduledAt <= :now"
          + " order by a.scheduledAt")
  List<AutoPayment> findScheduledBefore(
      @Param("status") AutoPaymentStatus status, @Param("now") Instant now, Limit limit);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from AutoPayment a where a.checkoutId = :checkoutId and a.status = :status")
  Optional<AutoPayment> findByCheckoutIdForUpdate(
      @Param("checkoutId") Long checkoutId, @Param("status") AutoPaymentStatus status);

  @Query(
      "select a.id from AutoPayment a where a.resultMailStatus = ResultMailStatus.PENDING"
          + " and a.resultMailNextAt <= :now order by a.resultMailNextAt")
  List<Long> findResultMailsDue(@Param("now") Instant now, Limit limit);

  /** 끝내 보내지 못한 결과 메일. {@code reason}은 이 버전이 모르는 값이어도 읽도록 글자 그대로 둔다. */
  record FailedResultMail(Long id, String reason, String errorCode, Instant createdAt) {}

  /** 결과 메일을 보내지 못한 것 중 그 오류가 아닌 것을 {@code after} 다음 번호부터(운영 알림). */
  @Query(
      "select new com.trupass.core.domain.autopayment.repository.AutoPaymentRepository$FailedResultMail("
          + "a.id, cast(a.reason as String), a.resultMailError, a.createdAt)"
          + " from AutoPayment a where a.resultMailStatus = ResultMailStatus.FAILED"
          + " and a.resultMailError <> :errorCode and a.id > :after order by a.id")
  List<FailedResultMail> findFailedResultMails(
      @Param("errorCode") String errorCode, @Param("after") Long after, Limit limit);

  /**
   * 조건부 자동 결제가 넘기는 자동 결제를 만든다. 같은 순간에 사용자가 다른 자동 결제를 켰으면 그 커밋을 기다렸다가 만들지 않는다. 제약 위반으로 실패하지 않으므로 부르는
   * 트랜잭션(검색 결과 저장)이 되돌려지지 않는다. 한 예약으로 두 번 만드는 것({@code uk_auto_payments_price_watch})은 그대로 실패한다.
   *
   * @return 만들었으면 1, 이미 다른 자동 결제가 있으면 0
   */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
          INSERT INTO auto_payments (user_id, search_id, search_version_no, status, charge,
              traveler_ids, personal_info_agreed_at, price_watch_id, max_amount, wait_minutes,
              created_at, updated_at)
          SELECT user_id, :searchId, :versionNo, 'PREPARING', 'NONE', traveler_ids,
              personal_info_agreed_at, id, target_amount, wait_minutes, :now, :now
          FROM price_watches WHERE id = :priceWatchId
          ON CONFLICT (user_id) WHERE status IN ('PREPARING', 'SCHEDULED', 'PAYING') DO NOTHING
          """,
      nativeQuery = true)
  int insertOfWatch(
      @Param("priceWatchId") Long priceWatchId,
      @Param("searchId") Long searchId,
      @Param("versionNo") int versionNo,
      @Param("now") Instant now);

  /** 탈퇴한 회원의 여행자 번호와 메일 링크를 지운다. */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          "UPDATE auto_payments SET traveler_ids = '{}', cancel_token_hash = NULL"
              + " WHERE user_id = :userId",
      nativeQuery = true)
  void clearPersonal(@Param("userId") Long userId);
}
