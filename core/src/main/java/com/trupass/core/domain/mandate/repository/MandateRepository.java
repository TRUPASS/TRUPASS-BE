package com.trupass.core.domain.mandate.repository;

import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MandateRepository extends JpaRepository<Mandate, Long> {

  /** 내 결제 권한 중 그 상태인 것. ACTIVE는 사용자마다 하나라 많아야 한 건이다. */
  Optional<Mandate> findByUserIdAndStatus(Long userId, MandateStatus status);

  /** 내 결제 권한 한 건. 남의 것이면 비어 있다. */
  Optional<Mandate> findByIdAndUserId(Long id, Long userId);
}
