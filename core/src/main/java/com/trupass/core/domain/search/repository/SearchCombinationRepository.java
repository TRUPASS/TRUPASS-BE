package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchCombination;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchCombinationRepository extends JpaRepository<SearchCombination, Long> {
  Optional<SearchCombination> findBySearchVersionId(Long searchVersionId);
}
