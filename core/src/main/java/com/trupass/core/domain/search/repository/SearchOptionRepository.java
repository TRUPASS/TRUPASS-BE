package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchOption;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchOptionRepository extends JpaRepository<SearchOption, Long> {
  List<SearchOption> findBySearchVersionIdOrderByRankAsc(Long searchVersionId);
}
