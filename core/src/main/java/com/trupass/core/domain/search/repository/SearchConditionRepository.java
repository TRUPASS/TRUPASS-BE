package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchCondition;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchConditionRepository extends JpaRepository<SearchCondition, Long> {
  List<SearchCondition> findBySearchVersionIdOrderBySortOrderAsc(Long searchVersionId);
}
