package com.trupass.core.domain.autopayment.repository;

import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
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

public interface PriceWatchRepository extends JpaRepository<PriceWatch, Long> {

  List<PriceWatch> findByUserIdOrderByIdDesc(Long userId, Limit limit);

  boolean existsByUserIdAndStatusIn(Long userId, Collection<PriceWatchStatus> statuses);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select w from PriceWatch w where w.id = :id")
  Optional<PriceWatch> findByIdForUpdate(@Param("id") Long id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select w from PriceWatch w where w.roundSearchId = :searchId")
  Optional<PriceWatch> findByRoundSearchForUpdate(@Param("searchId") Long searchId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select w from PriceWatch w where w.userId = :userId and w.status in :statuses")
  Optional<PriceWatch> findByUserIdForUpdate(
      @Param("userId") Long userId, @Param("statuses") Collection<PriceWatchStatus> statuses);

  /** 차례가 된 예약의 번호를 이른 것부터. 검색 자리를 기다리는 예약에 밀리지 않게 기한이 지난 것을 먼저 준다. */
  @Query(
      "select w.id from PriceWatch w where w.status in :statuses and w.nextCheckAt <= :now"
          + " order by case when w.deadlineAt <= :now then 0 else 1 end, w.nextCheckAt")
  List<Long> findDue(
      @Param("statuses") Collection<PriceWatchStatus> statuses,
      @Param("now") Instant now,
      Limit limit);

  /** 탈퇴한 회원의 여행자 번호를 지운다. */
  @Modifying(flushAutomatically = true)
  @Query(
      value = "UPDATE price_watches SET traveler_ids = '{}' WHERE user_id = :userId",
      nativeQuery = true)
  void clearPersonal(@Param("userId") Long userId);
}
