package com.trupass.core.domain.traveler.repository;

import com.trupass.core.domain.traveler.entity.Traveler;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface TravelerRepository extends JpaRepository<Traveler, Long> {

  /** 내 여행자 목록. 본인이 맨 앞이고 나머지는 등록 순이다. */
  List<Traveler> findAllByUserIdOrderBySelfDescIdAsc(Long userId);

  /** 내 여행자 한 건. 남의 것이면 비어 있다. */
  Optional<Traveler> findByIdAndUserId(Long id, Long userId);

  long countByUserId(Long userId);

  /** 본인으로 등록한 여행자가 있는지. */
  boolean existsByUserIdAndSelfTrue(Long userId);

  /** 그 여행자 말고 본인으로 등록한 여행자가 있는지(고칠 때). */
  boolean existsByUserIdAndSelfTrueAndIdNot(Long userId, Long id);

  /** 내 여행자 한 건을 지운다. 지운 행 수를 돌려준다(없거나 남의 것이면 0). */
  @Transactional
  @Modifying
  @Query("delete from Traveler t where t.id = :id and t.userId = :userId")
  int deleteByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);

  /** 이 사용자의 여행자를 모두 지운다(탈퇴). */
  @Transactional
  @Modifying
  @Query("delete from Traveler t where t.userId = :userId")
  int deleteAllByUserId(@Param("userId") Long userId);
}
