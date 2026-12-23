package com.trupass.core.domain.passkey.repository;

import com.trupass.core.domain.passkey.entity.PasskeyReset;
import com.trupass.core.domain.passkey.entity.enums.PasskeyResetStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface PasskeyResetRepository extends JpaRepository<PasskeyReset, Long> {

  Optional<PasskeyReset> findByUserIdAndStatus(Long userId, PasskeyResetStatus status);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select r from PasskeyReset r where r.userId = :userId"
          + " and r.status = com.trupass.core.domain.passkey.entity.enums.PasskeyResetStatus.REQUESTED")
  Optional<PasskeyReset> findOpenForUpdate(@Param("userId") Long userId);

  long countByUserIdAndRequestedAtAfter(Long userId, Instant after);

  /** 열린 요청을 취소한다. 없으면 0. 이미 열린 트랜잭션이 있으면 거기에 들어간다. */
  @Transactional
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update PasskeyReset r"
          + " set r.status = com.trupass.core.domain.passkey.entity.enums.PasskeyResetStatus.CANCELLED,"
          + " r.closeReason = :reason, r.closedAt = :now where r.userId = :userId"
          + " and r.status = com.trupass.core.domain.passkey.entity.enums.PasskeyResetStatus.REQUESTED")
  int cancelOpen(
      @Param("userId") Long userId, @Param("reason") String reason, @Param("now") Instant now);
}
