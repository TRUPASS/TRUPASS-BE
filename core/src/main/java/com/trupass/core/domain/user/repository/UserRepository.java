package com.trupass.core.domain.user.repository;

import com.trupass.core.domain.user.entity.User;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

  /**
   * Google 계정에 연결된 회원 행을 찾아 잠근다. 로그인도 개인정보(이메일 · 이름 · 사진)를 다시 쓰므로 {@link #findByIdForUpdate}처럼 탈퇴와
   * 한 줄로 세운다. 기다리는 사이 탈퇴했으면 Google 계정과의 연결이 끊겨 비어 있다. 트랜잭션 안에서만 쓸 수 있다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from User u where u.googleSub = :googleSub")
  Optional<User> findByGoogleSubForUpdate(@Param("googleSub") String googleSub);

  /**
   * 회원 행을 {@code SELECT ... FOR UPDATE}로 잠근다. 탈퇴와, 탈퇴 뒤에 남으면 안 되는 개인정보 쓰기(회원 정보 · 여행자)를 한 줄로 세운다.
   * 기다린 쪽은 먼저 끝난 트랜잭션이 커밋한 값으로 다시 판단한다(그사이 탈퇴했으면 탈퇴한 회원으로 읽힌다). 트랜잭션 안에서만 쓸 수 있다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from User u where u.id = :id")
  Optional<User> findByIdForUpdate(@Param("id") Long id);

  @Query(
      "select u.id from User u where u.withdrawnAt is not null and u.id > :afterId order by u.id")
  List<Long> findWithdrawnIds(@Param("afterId") long afterId, Limit limit);
}
