package com.trupass.core.domain.place.client;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;

/**
 * LLM 장소 선정. core가 장소 DB에서 추린 묶음별 후보와 웹 근거를 보내고, 후보 key로 고른 장소와 한국어 이름·종류·한 줄 이유를 받는다. 구현체는 {@code
 * trupass.clients.place-selection} 값으로 고른다(agent | mock).
 *
 * <p>실패해도 장소 추천 전체를 실패로 돌리지 않는다. service가 규칙 순위로 대신 고르고 안내 문장에 적는다.
 */
public interface PlaceSelectionClient {

  /** LLM을 부르는 구현인지. mock이면 false이고 service는 부르지 않고 규칙 순위로 고른다. */
  boolean enabled();

  /**
   * 후보 안에서 고른다.
   *
   * @throws com.trupass.core.global.apiPayload.exception.GeneralException 호출이 실패하거나 응답이 비면({@code
   *     PLACE502_3}), 시간이 초과되면({@code PLACE504_2}).
   */
  PlaceClientResDTO.Selection select(PlaceClientReqDTO.Selection request);
}
