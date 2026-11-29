package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SearchVersionRepository extends JpaRepository<SearchVersion, Long> {
  Optional<SearchVersion> findBySearchIdAndVersionNo(Long searchId, int versionNo);

  /** 한 검색의 버전 전체. 최신부터(검색 기록). */
  List<SearchVersion> findBySearchIdOrderByVersionNoDesc(Long searchId);

  boolean existsByUserIdAndStatus(Long userId, SearchStatus status);

  List<SearchVersion> findByStatus(SearchStatus status);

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
