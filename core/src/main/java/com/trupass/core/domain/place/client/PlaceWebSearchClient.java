package com.trupass.core.domain.place.client;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.List;

/**
 * 장소 추천의 웹 근거 검색. 구현체는 {@code trupass.clients.place-web-search} 값으로 고른다(searxng | tavily | exa |
 * mock).
 *
 * <p>결과는 근거(제목·발췌·링크)다. 검색 API 약관상 AI 입력이 허용된 엔진만 구현한다. 네이버·카카오 검색은 여기가 아니라 {@link
 * ReviewLinkClient}(표시 전용)로 간다.
 */
public interface PlaceWebSearchClient {

  /** 엔진 이름. 설정 값과 같다(소문자). */
  String engine();

  /** 키나 주소가 설정돼 있어 실제로 부를 수 있는지. */
  boolean configured();

  /**
   * 근거 목록. 결과가 없으면 빈 목록이다.
   *
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 설정이 없거나({@code
   *     PLACE503_1}) 호출이 실패하면({@code PLACE502_1}, {@code PLACE504_1}).
   */
  List<PlaceClientResDTO.WebDocument> search(PlaceClientReqDTO.WebSearch request);
}
