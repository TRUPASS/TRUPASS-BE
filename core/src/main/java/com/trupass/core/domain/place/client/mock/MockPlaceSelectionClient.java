package com.trupass.core.domain.place.client.mock;

import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;

/**
 * agent 없이 띄울 때 쓰는 장소 선정. LLM 결과를 지어내지 않는다. {@link #enabled()}가 false라 service는 부르지 않고 규칙 순위로 고른다.
 */
public class MockPlaceSelectionClient implements PlaceSelectionClient {

  @Override
  public boolean enabled() {
    return false;
  }

  @Override
  public PlaceClientResDTO.Selection select(PlaceClientReqDTO.Selection request) {
    throw new GeneralException(PlaceErrorCode.SELECTION_FAILED);
  }
}
