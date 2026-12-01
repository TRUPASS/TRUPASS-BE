package com.trupass.core.domain.search.repository;

import com.trupass.core.domain.search.entity.SearchStayOffer;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public interface SearchStayOfferRepository extends JpaRepository<SearchStayOffer, Long> {
  Optional<SearchStayOffer> findByIdAndSearchVersionId(Long id, Long searchVersionId);

  /**
   * 좌표가 없는 숙소에 찾은 위치를 적는다. 이미 좌표가 있으면 그대로 두고, 주소는 비어 있을 때만 채운다. 외부 호출이 끝난 뒤 짧은 트랜잭션 하나로 적는다.
   *
   * @return 바뀐 행 수(0 또는 1).
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  @Modifying
  @Query(
      "update SearchStayOffer s set s.latitude = :latitude, s.longitude = :longitude,"
          + " s.address = coalesce(s.address, :address)"
          + " where s.id = :id and (s.latitude is null or s.longitude is null)")
  int locate(
      @Param("id") Long id,
      @Param("latitude") double latitude,
      @Param("longitude") double longitude,
      @Param("address") String address);
}
