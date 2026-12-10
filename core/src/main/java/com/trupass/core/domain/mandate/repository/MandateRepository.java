package com.trupass.core.domain.mandate.repository;

import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MandateRepository extends JpaRepository<Mandate, Long> {

  /** 내 결제 권한 중 그 상태인 것. ACTIVE는 사용자마다 하나라 많아야 한 건이다. */
  Optional<Mandate> findByUserIdAndStatus(Long userId, MandateStatus status);

  /** 내 결제 권한 한 건. 남의 것이면 비어 있다. */
  Optional<Mandate> findByIdAndUserId(Long id, Long userId);

  /**
   * 내 결제 권한 한 건을 {@code SELECT ... FOR UPDATE}로 잠근다. 폐기가 같은 권한을 동시에 바꾸는 등록 · 폐기와 한 줄로 서고, 기다린 쪽은 먼저
   * 끝난 트랜잭션이 커밋한 상태로 다시 판단한다. 남의 것이면 비어 있다. 트랜잭션 안에서만 쓸 수 있다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select m from Mandate m where m.id = :id and m.userId = :userId")
  Optional<Mandate> findForUpdate(@Param("id") Long id, @Param("userId") Long userId);

  /**
   * 내 ACTIVE 결제 권한을 {@code SELECT ... FOR UPDATE}로 잠근다. 새 권한 등록이 기존 권한을 닫을 때와 탈퇴할 때 폐기에 쓴다. 트랜잭션
   * 안에서만 쓸 수 있다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select m from Mandate m where m.userId = :userId"
          + " and m.status = com.trupass.core.domain.mandate.entity.enums.MandateStatus.ACTIVE")
  Optional<Mandate> findActiveForUpdate(@Param("userId") Long userId);
}
