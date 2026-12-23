package com.trupass.core.domain.place.client;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.List;
import java.util.Map;

/**
 * 걸어가는 실제 길의 시간과 거리(Google Routes). 유료이고 약관상 저장하면 안 되므로, 화면에 보여 줄 때마다 부르고 어디에도 두지 않는다. 화면에는 "Google
 * Maps" 출처와 도보 경로 안내 문구를 함께 보여야 한다.
 */
public interface WalkRouteClient {
  /** 한 번에 물을 수 있는 도착지 수. 도착지마다 요금이 붙는다. */
  int MAX_DESTINATIONS = 20;

  /** 키가 있고 켜져 있어서 부를 수 있는지. false면 {@link #walk}를 부르지 않는다. */
  boolean enabled();

  /**
   * 출발지에서 도착지마다 걸어가는 길.
   *
   * @return 열쇠는 도착지 순서(0부터). 길을 못 찾은 도착지는 들어 있지 않다
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 호출이 실패했거나 한도가 차서 부르지 못했을
   *     때
   */
  Map<Integer, PlaceClientResDTO.WalkRoute> walk(
      PlaceClientReqDTO.Point origin, List<PlaceClientReqDTO.Point> destinations);
}
