package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchFlightStay;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SearchFlightStayRepository extends JpaRepository<SearchFlightStay, Long> {
  List<SearchFlightStay> findBySearchVersionIdOrderByFlightOfferIdAscStayRankAsc(
      Long searchVersionId);
}
