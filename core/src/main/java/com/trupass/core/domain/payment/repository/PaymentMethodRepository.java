package com.trupass.core.domain.payment.repository;

import com.trupass.core.domain.payment.entity.PaymentMethod;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentMethodRepository extends JpaRepository<PaymentMethod, Long> {

  /** 내 카드 중 그 상태인 것을 최근 등록 순으로. */
  List<PaymentMethod> findAllByUserIdAndStatusOrderByIdDesc(
      Long userId, PaymentMethodStatus status);

  /** 내 결제수단 중 그 상태인 한 건. 남의 것이거나 상태가 다르면 비어 있다. */
  Optional<PaymentMethod> findByIdAndUserIdAndStatus(
      Long id, Long userId, PaymentMethodStatus status);

  /**
   * 내 ACTIVE 결제수단 한 건을 {@code SELECT ... FOR UPDATE}로 잠근다. 카드 삭제와 결제 권한 연결이 같은 카드를 동시에 바꾸지 못하게 한 줄로
   * 세운다. 기다린 쪽은 먼저 끝난 트랜잭션이 커밋한 값으로 다시 판단한다(그사이 삭제됐으면 비어 있다). 트랜잭션 안에서만 쓸 수 있다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select p from PaymentMethod p where p.id = :id and p.userId = :userId"
          + " and p.status = com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus.ACTIVE")
  Optional<PaymentMethod> findActiveForUpdate(@Param("id") Long id, @Param("userId") Long userId);

  /**
   * 내 결제수단 한 건(삭제한 것 포함)을 {@code SELECT ... FOR UPDATE}로 잠근다. 결제 권한 연결을 풀 때 쓴다. 잠그지 않고 읽으면 그사이 커밋된
   * 삭제(DELETED)를 읽은 값(ACTIVE)으로 덮어쓸 수 있다. 트랜잭션 안에서만 쓸 수 있다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from PaymentMethod p where p.id = :id and p.userId = :userId")
  Optional<PaymentMethod> findForUpdate(@Param("id") Long id, @Param("userId") Long userId);
}
