package com.trupass.core.domain.place.repository;

import com.trupass.core.domain.place.entity.PlaceRecommendationSource;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlaceRecommendationSourceRepository
    extends JpaRepository<PlaceRecommendationSource, Long> {
  List<PlaceRecommendationSource> findByRecommendationIdOrderBySourceNoAsc(Long recommendationId);
}
