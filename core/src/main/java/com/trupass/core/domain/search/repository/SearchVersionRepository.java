package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.SearchOrigin;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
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

public interface SearchVersionRepository extends JpaRepository<SearchVersion, Long> {
  Optional<SearchVersion> findBySearchIdAndVersionNo(Long searchId, int versionNo);

  /** 한 검색의 버전 전체. 최신부터(검색 기록). */
  List<SearchVersion> findBySearchIdOrderByVersionNoDesc(Long searchId);

  /**
   * 한 사용자의 검색마다 버전 하나: 상태가 {@code statuses}인 버전 중 번호가 가장 큰 것. 그런 버전이 없는 검색과 조건부 자동 결제가 돌린 검색은 나오지
   * 않는다. 최근에 시작한 것부터.
   *
   * <p>내 검색은 {@code idx_searches_user_id}로, 검색의 버전은 {@code (search_id, version_no)} 유니크 인덱스로 찾는다.
   */
  @Query(
      """
      select v from SearchVersion v
      where v.searchId in (select s.id from Search s where s.userId = :userId)
        and v.status in :statuses
        and v.origin = com.trupass.core.domain.search.entity.enums.SearchOrigin.USER
        and v.versionNo = (
          select max(o.versionNo) from SearchVersion o
          where o.searchId = v.searchId and o.status in :statuses)
      order by v.startedAt desc, v.searchId desc
      """)
  List<SearchVersion> findLatestPerSearchByUserIdAndStatusIn(
      @Param("userId") Long userId,
      @Param("statuses") Collection<SearchStatus> statuses,
      Limit limit);

  boolean existsByUserIdAndStatusAndOrigin(Long userId, SearchStatus status, SearchOrigin origin);

  List<SearchVersion> findByStatus(SearchStatus status);

  int countByOriginAndStatus(SearchOrigin origin, SearchStatus status);

  /** 다시 하는 검색을 세고 시작하는 일을 서버 여러 대가 함께 하지 못하게 한다. 트랜잭션이 끝나면 풀린다. */
  @Query(
      value = "SELECT 1 FROM pg_advisory_xact_lock(hashtext('search-watch-start'))",
      nativeQuery = true)
  int lockWatchStart();

  /** {@code askedUntil}까지 질문하고 답을 받지 못한 버전을 실패로 끝낸다. 그사이 답했거나 취소한 버전은 바꾸지 않는다. */
  @Modifying(clearAutomatically = true)
  @Query(
      """
      update SearchVersion v
      set v.status = com.trupass.core.domain.search.entity.enums.SearchStatus.FAILED,
          v.failureCode = :code,
          v.failureReason = :reason,
          v.completedAt = :now
      where v.status = com.trupass.core.domain.search.entity.enums.SearchStatus.NEEDS_INPUT
        and v.askedAt <= :askedUntil
      """)
  int failUnanswered(
      @Param("askedUntil") Instant askedUntil,
      @Param("code") String code,
      @Param("reason") String reason,
      @Param("now") Instant now);

  /** 행을 잠그고 읽는다. 취소와 검색 단계 저장이 같은 행을 동시에 바꾸지 않게 해서, 취소한 검색이 완료로 덮어써지지 않게 한다. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select v from SearchVersion v where v.id = :id")
  Optional<SearchVersion> findByIdForUpdate(@Param("id") Long id);

  /** 취소용. 같은 트랜잭션에서 버전을 먼저 읽어 두면 잠금 조회가 캐시된 옛 상태를 돌려줄 수 있어서, 처음부터 잠그고 읽는다. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select v from SearchVersion v where v.searchId = :searchId and v.versionNo = :versionNo")
  Optional<SearchVersion> findBySearchIdAndVersionNoForUpdate(
      @Param("searchId") Long searchId, @Param("versionNo") int versionNo);
}
