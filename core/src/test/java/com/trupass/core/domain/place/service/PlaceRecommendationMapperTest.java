package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PlaceRecommendationMapperTest {

  @Test
  void 지도_링크는_현지_이름과_도시_주소로_찾고_주소가_없으면_좌표로_찾는다() {
    assertThat(PlaceRecommendationMapper.mapUrl("サントリー美術館", "TYO", "赤坂9丁目7-4", 35.6663, 139.7310))
        .isEqualTo(
            "https://www.google.com/maps/search/?api=1&query="
                + "%E3%82%B5%E3%83%B3%E3%83%88%E3%83%AA%E3%83%BC%E7%BE%8E%E8%A1%93%E9%A4%A8"
                + "+%E6%9D%B1%E4%BA%AC+%E8%B5%A4%E5%9D%829%E4%B8%81%E7%9B%AE7-4");
    assertThat(PlaceRecommendationMapper.mapUrl("たましん美術館", "TYO", null, 35.7, 139.41))
        .isEqualTo("https://www.google.com/maps/search/?api=1&query=35.700000%2C139.410000");
  }

  @Test
  void 일본_밖_도시는_지도_링크에_도시_영문명을_붙인다() {
    assertThat(
            PlaceRecommendationMapper.mapUrl(
                "Cầu Rồng", "DAD", "Nguyễn Văn Linh", 16.0612, 108.2272))
        .isEqualTo(
            "https://www.google.com/maps/search/?api=1&query="
                + "C%E1%BA%A7u+R%E1%BB%93ng+Da+Nang+Nguy%E1%BB%85n+V%C4%83n+Linh");
    // 모르는 도시면 도시 이름 없이 찾는다
    assertThat(PlaceRecommendationMapper.mapUrl("Somewhere", "ZZZ", "Main St", 1.0, 2.0))
        .isEqualTo("https://www.google.com/maps/search/?api=1&query=Somewhere+Main+St");
  }
}
