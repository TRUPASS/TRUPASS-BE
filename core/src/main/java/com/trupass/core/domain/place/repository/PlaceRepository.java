package com.trupass.core.domain.place.repository;

import com.trupass.core.domain.place.entity.Place;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PlaceRepository extends JpaRepository<Place, Long> {

  /** 도시에 넣은 데이터의 Overture 릴리스. 아직 넣지 않은 도시면 빈 값. */
  @Query("select max(p.dataRelease) from Place p where p.cityCode = :city")
  Optional<String> findDataRelease(@Param("city") String cityCode);

  /**
   * 한 점에서 {@code minRadius}보다 멀고 {@code radius} 안인 장소. 위도·경도 범위로 먼저 자르고(인덱스) 하버사인 공식으로 직선거리를 잰다.
   *
   * <p>반경 안에 장소가 많으면(도쿄 음식점은 1km 안에 수천 곳) 기본 점수 순으로 {@code limit}개만 가져온다. 기본 점수는 service의 점수와 같은
   * 항목(신뢰도·출처 수·웹사이트)이다. 가까운 범위와 넓힌 범위의 바깥 고리를 따로 불러야 바깥 고리의 높은 점수 장소가 가까운 곳을 {@code limit}에서 밀어내지
   * 않는다. 열 별칭은 PostgreSQL이 소문자로 바꾸지 않게 따옴표로 감싼다.
   */
  @Query(
      value =
          """
          SELECT p.id AS "id", p.source_id AS "sourceId", p.name AS "name", p.name_alt AS "nameAlt",
                 p.place_group AS "placeGroup", p.category AS "category",
                 p.latitude AS "latitude", p.longitude AS "longitude",
                 p.confidence AS "confidence", p.source_count AS "sourceCount",
                 p.website AS "website", p.address AS "address", d.meters AS "distanceMeters"
          FROM places p
          CROSS JOIN LATERAL (
            SELECT 2 * 6371000 * asin(sqrt(
                     power(sin(radians(p.latitude - :lat) / 2), 2)
                     + cos(radians(:lat)) * cos(radians(p.latitude))
                       * power(sin(radians(p.longitude - :lon) / 2), 2))) AS meters
          ) d
          WHERE p.city_code = :city
            AND p.place_group = :placeGroup
            AND p.latitude BETWEEN :latMin AND :latMax
            AND p.longitude BETWEEN :lonMin AND :lonMax
            AND d.meters > :minRadius
            AND d.meters <= :radius
          ORDER BY p.confidence + LEAST(p.source_count - 1, 2) * 0.15
                   + CASE WHEN p.website IS NULL THEN 0 ELSE 0.1 END DESC,
                   d.meters
          LIMIT :limit
          """,
      nativeQuery = true)
  List<NearbyPlace> findNearby(
      @Param("city") String cityCode,
      @Param("placeGroup") String placeGroup,
      @Param("lat") double latitude,
      @Param("lon") double longitude,
      @Param("latMin") double latMin,
      @Param("latMax") double latMax,
      @Param("lonMin") double lonMin,
      @Param("lonMax") double lonMax,
      @Param("minRadius") double minRadiusMeters,
      @Param("radius") double radiusMeters,
      @Param("limit") int limit);
}
