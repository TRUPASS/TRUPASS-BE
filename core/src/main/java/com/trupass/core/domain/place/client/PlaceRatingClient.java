package com.trupass.core.domain.place.client;

import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.Optional;

/**
 * 지도 서비스(Google Places)의 장소 평점. 유료이고 약관상 저장하면 안 되므로, 화면에 보여 줄 때마다 부르고 어디에도 두지 않는다. 화면에는 "Google
 * Maps" 출처를 함께 보여야 하고, Google이 아닌 지도와 같이 쓰지 않는다.
 */
public interface PlaceRatingClient {

  /** 키가 있고 켜져 있어서 부를 수 있는지. false면 {@link #rating}을 부르지 않는다. */
  boolean enabled();

  /**
   * 이름과 좌표로 장소를 찾아 평점을 준다. 그 장소가 없거나 평점이 없으면 빈 값이다.
   *
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 호출이 실패했거나 한도가 차서 부르지 못했을
   *     때
   */
  Optional<PlaceClientResDTO.MapRating> rating(String name, double latitude, double longitude);
}
