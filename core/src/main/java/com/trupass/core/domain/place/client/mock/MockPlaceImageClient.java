package com.trupass.core.domain.place.client.mock;

import com.trupass.core.domain.place.client.PlaceImageClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.Optional;

/** 키 없이 띄울 때 쓰는 사진 검색. 사진을 지어내지 않고 빈 값을 돌려준다(화면은 사진 자리를 기본 모양으로 채운다). */
public class MockPlaceImageClient implements PlaceImageClient {

  @Override
  public Optional<PlaceClientResDTO.PlaceImage> search(String query) {
    return Optional.empty();
  }
}
