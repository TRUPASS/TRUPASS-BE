package com.trupass.core.domain.place.client.mock;

import com.trupass.core.domain.place.client.PlaceRatingClient;
import com.trupass.core.domain.place.client.WalkRouteClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 키가 없거나 꺼 둔 서버의 평점 · 도보 경로. 지어낸 값을 주지 않고 비워 둔다. */
public final class DisabledPlaceMapInfo implements PlaceRatingClient, WalkRouteClient {

  @Override
  public boolean enabled() {
    return false;
  }

  @Override
  public Optional<PlaceClientResDTO.MapRating> rating(
      String name, double latitude, double longitude) {
    return Optional.empty();
  }

  @Override
  public Map<Integer, PlaceClientResDTO.WalkRoute> walk(
      PlaceClientReqDTO.Point origin, List<PlaceClientReqDTO.Point> destinations) {
    return Map.of();
  }
}
