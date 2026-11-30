package com.trupass.core.domain.place.client.mock;

import com.trupass.core.domain.place.client.ReviewLinkClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import java.util.List;

/** 키 없이 띄울 때 쓰는 후기 검색. 후기를 지어내지 않고 빈 목록을 돌려준다(화면은 "아직 검색된 후기가 없습니다"). */
public class MockReviewLinkClient implements ReviewLinkClient {

  @Override
  public List<PlaceClientResDTO.ReviewLink> search(PlaceClientReqDTO.ReviewSearch request) {
    return List.of();
  }
}
