package com.trupass.core.domain.autopayment.repository;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AutoPaymentRepository extends JpaRepository<AutoPayment, Long> {

  Optional<AutoPayment> findBySearchIdAndSearchVersionNo(Long searchId, int searchVersionNo);

  /** 그 상태의 자동 결제. 한 사람에 하나뿐인 상태들로만 부른다. */
  Optional<AutoPayment> findByUserIdAndStatusIn(
      Long userId, Collection<AutoPaymentStatus> statuses);

  boolean existsByUserIdAndStatusIn(Long userId, Collection<AutoPaymentStatus> statuses);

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
}
