package com.trupass.core.domain.place.client;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.List;

/**
 * 화면의 "웹 검색으로 찾은 후기" 목록(표시 전용). 구현체는 {@code trupass.clients.review-link} 값으로 고른다(kakao | mock).
 *
 * <p>결과는 받은 그대로 화면에만 낸다. LLM 입력, 순위 계산, 오래 저장하기에 쓰지 않는다. 카카오 검색 API는 데브톡 답변상 결과를 외부 LLM으로 보내는 것이
 * 제한되고 제목·링크 노출은 허용된다.
 */
public interface ReviewLinkClient {

  /**
   * 후기 목록. 결과가 없으면 빈 목록이다.
   *
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 설정이 없거나({@code
   *     PLACE503_1}) 호출이 실패하면({@code PLACE502_2}, {@code PLACE504_1}).
   */
  List<PlaceClientResDTO.ReviewLink> search(PlaceClientReqDTO.ReviewSearch request);
}
