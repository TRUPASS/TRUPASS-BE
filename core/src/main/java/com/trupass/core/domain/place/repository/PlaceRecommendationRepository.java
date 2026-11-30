package com.trupass.core.domain.place.repository;

import com.trupass.core.domain.place.entity.PlaceRecommendation;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PlaceRecommendationRepository extends JpaRepository<PlaceRecommendation, Long> {

  /** 이 검색 버전의 가장 최근 추천. */
  Optional<PlaceRecommendation> findFirstBySearchVersionIdOrderByRecommendationNoDesc(
      Long searchVersionId);

  /** 이 검색 버전의 추천 전체(오래된 것부터). 수정 요청을 이어 붙일 때 쓴다. */
  List<PlaceRecommendation> findBySearchVersionIdOrderByRecommendationNoAsc(Long searchVersionId);

  @Query(
      "select coalesce(max(r.recommendationNo), 0) from PlaceRecommendation r"
          + " where r.searchVersionId = :searchVersionId")
  int findMaxRecommendationNo(@Param("searchVersionId") Long searchVersionId);
}
