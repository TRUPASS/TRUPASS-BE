package com.trupass.core.domain.place.repository;

import com.trupass.core.domain.place.entity.PlaceRecommendationReview;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PlaceRecommendationReviewRepository
    extends JpaRepository<PlaceRecommendationReview, Long> {
  List<PlaceRecommendationReview> findByItemIdInOrderByItemIdAscPositionAsc(
      Collection<Long> itemIds);

  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("delete from PlaceRecommendationReview r where r.itemId in :itemIds")
  int deleteByItemIds(@Param("itemIds") Collection<Long> itemIds);
}
