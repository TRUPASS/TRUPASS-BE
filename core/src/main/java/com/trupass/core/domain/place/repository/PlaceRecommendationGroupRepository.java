package com.trupass.core.domain.place.repository;

import com.trupass.core.domain.place.entity.PlaceRecommendationGroup;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlaceRecommendationGroupRepository
    extends JpaRepository<PlaceRecommendationGroup, Long> {
  List<PlaceRecommendationGroup> findByRecommendationIdOrderByPositionAsc(Long recommendationId);
}
