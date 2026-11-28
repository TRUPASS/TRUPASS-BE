package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchFlightOffer;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchFlightOfferRepository extends JpaRepository<SearchFlightOffer, Long> {
  List<SearchFlightOffer> findBySearchVersionIdOrderByPriceKrwAscIdAsc(Long searchVersionId);

  Optional<SearchFlightOffer> findByIdAndSearchVersionId(Long id, Long searchVersionId);

  /** 결과 화면 순위가 붙은 항공만, 순위 순서로. */
  List<SearchFlightOffer> findBySearchVersionIdAndResultRankNotNullOrderByResultRankAsc(
      Long searchVersionId);
}
