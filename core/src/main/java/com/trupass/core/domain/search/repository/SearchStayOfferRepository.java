package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchStayOffer;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchStayOfferRepository extends JpaRepository<SearchStayOffer, Long> {
  List<SearchStayOffer> findBySearchVersionIdOrderByPriceKrwAscIdAsc(Long searchVersionId);

  Optional<SearchStayOffer> findByIdAndSearchVersionId(Long id, Long searchVersionId);
}
