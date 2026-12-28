package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchAlternative;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchAlternativeRepository extends JpaRepository<SearchAlternative, Long> {
  List<SearchAlternative> findBySearchVersionIdOrderByRankAsc(Long searchVersionId);
}
