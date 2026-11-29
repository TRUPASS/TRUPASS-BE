package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.Search;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchRepository extends JpaRepository<Search, Long> {
  Optional<Search> findByIdAndUserId(Long id, Long userId);
}
