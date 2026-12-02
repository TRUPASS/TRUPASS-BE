package com.trupass.core.domain.place.client;

import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.Optional;

/**
 * 지도 서비스(Google Places)의 장소 사진. 이미지 검색({@link PlaceImageClient})으로 대표 사진을 못 찾은 장소에만 쓴다.
 *
 * <p>세 단계로 나눈 것은 마지막 단계({@link #photoUri})만 유료라서다. 사진이 있다고 확인된 장소에만 유료 호출을 쓴다. 결과는 화면 표시 전용이고, 사진
 * 이름 · 주소는 DB에 저장하지 않는다(Google 약관). 화면에는 "Google Maps" 출처를 함께 보여야 한다.
 */
public interface PlaceMapPhotoClient {

  /** 키가 있고 켜져 있어서 부를 수 있는지. false면 나머지 메서드를 부르지 않는다. */
  boolean enabled();

  /**
   * 이름과 좌표로 장소 ID를 찾는다(무료). 좌표 주변 약 500m 안에서만 찾고, 못 찾으면 빈 값이다.
   *
   * @param name 현지 이름.
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 호출이 실패했거나 부르지 못했을 때(못 찾은
   *     것과 나눈다).
   */
  Optional<String> placeId(String name, double latitude, double longitude);

  /**
   * 장소의 첫 번째 사진 정보(무료). 사진이 없으면 빈 값이다.
   *
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 호출이 실패했을 때.
   */
  Optional<PlaceClientResDTO.MapPhotoRef> firstPhoto(String placeId);

  /**
   * 사진 주소(유료). 받은 주소를 쓸 수 없으면 빈 값이다.
   *
   * @param photoName {@link PlaceClientResDTO.MapPhotoRef#name()}.
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 호출이 실패했거나 월 한도가 차서 부르지
   *     못했을 때.
   */
  Optional<String> photoUri(String photoName, int maxWidthPx);
}
