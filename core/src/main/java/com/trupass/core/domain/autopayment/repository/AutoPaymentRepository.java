package com.trupass.core.domain.autopayment.repository;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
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

  /** 탈퇴한 회원의 여행자 번호와 메일 링크를 지운다. */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          "UPDATE auto_payments SET traveler_ids = '{}', cancel_token_hash = NULL"
              + " WHERE user_id = :userId",
      nativeQuery = true)
  void clearPersonal(@Param("userId") Long userId);
}
