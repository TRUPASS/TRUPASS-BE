package com.trupass.core.domain.place.repository;

import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlaceRecommendationItemRepository
    extends JpaRepository<PlaceRecommendationItem, Long> {
  List<PlaceRecommendationItem> findByRecommendationIdOrderByDisplayNoAsc(Long recommendationId);

  int countByRecommendationId(Long recommendationId);
}
