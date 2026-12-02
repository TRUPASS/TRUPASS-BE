package com.trupass.core.domain.passkey.repository;

import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * 패스키 저장소. 쓰는 쿼리에는 {@code Transactional}을 직접 붙였다. service가 Redis 호출을 DB 트랜잭션 밖에 두려고 트랜잭션을 열지 않으므로,
 * 여기서 한 문장짜리 트랜잭션으로 끝낸다(이미 열린 트랜잭션이 있으면 거기에 들어간다).
 */
public interface PasskeyCredentialRepository extends JpaRepository<PasskeyCredential, Long> {

  /** 내 패스키를 등록 순으로. */
  List<PasskeyCredential> findAllByUserIdOrderByIdAsc(Long userId);

  Optional<PasskeyCredential> findByCredentialId(String credentialId);

  /** 내 패스키 한 건. 남의 것이면 비어 있다. */
  Optional<PasskeyCredential> findByIdAndUserId(Long id, Long userId);

  boolean existsByUserId(Long userId);

  boolean existsByIdAndUserId(Long id, Long userId);

  boolean existsByCredentialId(String credentialId);

  long countByUserId(Long userId);

  /** 인증에 성공한 패스키의 서명 횟수 · 백업 상태 · 마지막 사용 시각을 적는다. */
  @Transactional
  @Modifying
  @Query(
      "update PasskeyCredential p set p.signCount = :signCount, p.backedUp = :backedUp,"
          + " p.lastUsedAt = :usedAt where p.id = :id")
  int recordUse(
      @Param("id") Long id,
      @Param("signCount") long signCount,
      @Param("backedUp") boolean backedUp,
      @Param("usedAt") Instant usedAt);

  /** 내 패스키 한 건을 지운다. 지운 행 수를 돌려준다(없거나 남의 것이면 0). */
  @Transactional
  @Modifying
  @Query("delete from PasskeyCredential p where p.id = :id and p.userId = :userId")
  int deleteByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);

  /** 이 사용자의 패스키를 모두 지운다(탈퇴). */
  @Transactional
  @Modifying
  @Query("delete from PasskeyCredential p where p.userId = :userId")
  int deleteAllByUserId(@Param("userId") Long userId);
}
