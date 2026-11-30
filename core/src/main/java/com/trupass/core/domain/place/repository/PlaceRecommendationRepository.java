package com.trupass.core.domain.place.repository;

import com.trupass.core.domain.place.entity.PlaceRecommendation;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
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

  /**
   * 후기를 다시 찾을 차례를 잡는다. 다시 찾을 시각이 지났을 때만 {@code claimUntil}로 미루고 1을 돌려준다. 동시에 여러 요청이 와도 한 요청만 1을
   * 받는다(나머지는 0, 저장된 후기를 그대로 쓴다).
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update PlaceRecommendation r set r.reviewsExpireAt = :claimUntil"
          + " where r.id = :id and r.reviewsExpireAt <= :now")
  int claimReviewRefresh(
      @Param("id") Long id, @Param("now") Instant now, @Param("claimUntil") Instant claimUntil);

  /** 후기를 바꾸는 동안 같은 추천의 다른 쓰기를 기다리게 한다. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r from PlaceRecommendation r where r.id = :id")
  Optional<PlaceRecommendation> findForUpdate(@Param("id") Long id);
}
