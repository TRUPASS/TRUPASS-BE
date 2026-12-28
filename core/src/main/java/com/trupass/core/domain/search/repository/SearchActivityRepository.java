package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchActivity;
import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface SearchActivityRepository extends JpaRepository<SearchActivity, Long> {
  List<SearchActivity> findBySearchVersionIdOrderByIdAsc(Long searchVersionId);

  /** 취소하거나 끝난 검색에는 적지 않는다. 버전 행을 잠가, 취소와 겹치면 취소가 끝난 뒤 상태를 다시 본다. */
  @Transactional
  @Modifying
  @Query(
      value =
          """
          INSERT INTO search_activities (search_version_id, text, created_at)
          SELECT v.id, :text, :now FROM search_versions v
          WHERE v.id = :versionId AND v.status = 'IN_PROGRESS'
          FOR SHARE
          """,
      nativeQuery = true)
  int insertIfInProgress(
      @Param("versionId") Long versionId, @Param("text") String text, @Param("now") Instant now);
}
