package com.trupass.core.domain.place.client.mock;

import com.trupass.core.domain.place.client.PlaceWebSearchClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.List;

/**
 * 키 없이 띄울 때 쓰는 엔진. 근거를 지어내지 않고 빈 목록을 돌려준다. 그러면 장소 데이터(거리·신뢰도)만으로 순위가 정해진다.
 *
 * <p>근거가 있는 흐름은 테스트에서 client를 가짜로 바꿔 확인한다.
 */
public class MockPlaceWebSearchClient implements PlaceWebSearchClient {
  public static final String ENGINE = "mock";

  @Override
  public String engine() {
    return ENGINE;
  }

  @Override
  public boolean configured() {
    return true;
  }

  @Override
  public List<PlaceClientResDTO.WebDocument> search(PlaceClientReqDTO.WebSearch request) {
    return List.of();
  }
}
