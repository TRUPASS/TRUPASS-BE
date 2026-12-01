package com.trupass.core.domain.place.client;

import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.Optional;

/**
 * 추천 장소의 대표 사진(표시 전용). 구현체는 후기와 같은 {@code trupass.clients.review-link} 값으로 고른다(kakao | mock).
 *
 * <p>결과는 받은 그대로 화면에만 낸다. LLM 입력, 순위 계산에 쓰지 않는다({@link ReviewLinkClient}와 같은 규칙).
 */
public interface PlaceImageClient {

  /**
   * 대표 사진 한 장. 결과가 없으면 빈 값이다.
   *
   * @param query 검색어(보통 "도시 장소 이름", 후기 검색과 같다).
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 설정이 없거나({@code
   *     PLACE503_1}) 호출이 실패하면({@code PLACE502_4}, {@code PLACE504_1}).
   */
  Optional<PlaceClientResDTO.PlaceImage> search(String query);
}
