package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import org.junit.jupiter.api.Test;

class PlaceKindsTest {

  @Test
  void 분류를_한국어_종류로_옮기고_모르는_분류는_묶음_이름을_쓴다() {
    assertThat(PlaceKinds.label("国立西洋美術館", "art_museum", PlaceGroup.SIGHT)).isEqualTo("미술관");
    assertThat(PlaceKinds.label("一蘭", "ramen_restaurant", PlaceGroup.FOOD)).isEqualTo("라멘집");
    assertThat(PlaceKinds.label("養老乃瀧", "sake_bar", PlaceGroup.FOOD)).isEqualTo("이자카야");
    assertThat(PlaceKinds.label("エキュート上野", "shopping_mall", PlaceGroup.SHOPPING)).isEqualTo("쇼핑몰");
    assertThat(PlaceKinds.label("何か", "unknown_thing", PlaceGroup.SIGHT)).isEqualTo("명소");
    assertThat(PlaceKinds.label("何か", null, PlaceGroup.FOOD)).isEqualTo("음식점");
    assertThat(PlaceKinds.label("何か", null, PlaceGroup.SHOPPING)).isEqualTo("가게");
  }

  @Test
  void 신사와_절은_분류보다_이름을_믿는다() {
    // Overture는 신사를 교회로 분류하기도 한다
    assertThat(PlaceKinds.label("五條天神社", "christian_place_of_worship", PlaceGroup.SIGHT))
        .isEqualTo("신사");
    assertThat(PlaceKinds.label("上野東照宮", "landmark_and_historical_building", PlaceGroup.SIGHT))
        .isEqualTo("신사");
    assertThat(PlaceKinds.label("寛永寺", "christian_place_of_worship", PlaceGroup.SIGHT))
        .isEqualTo("절");
    assertThat(PlaceKinds.label("浅草寺 (Senso-ji)", "buddhist_place_of_worship", PlaceGroup.SIGHT))
        .isEqualTo("절");
    // 음식점 이름의 寺는 보지 않는다
    assertThat(PlaceKinds.label("寺カフェ", "cafe", PlaceGroup.FOOD)).isEqualTo("카페");
  }

  @Test
  void 이유는_근거_수나_거리로_쓴다() {
    assertThat(PlaceKinds.why("미술관", 2, 437)).isEqualTo("웹 검색 결과 2건에 나온 미술관");
    assertThat(PlaceKinds.why("라멘집", 0, 378)).isEqualTo("숙소에서 도보 약 7분 거리의 라멘집");
    assertThat(PlaceKinds.why("공원", 0, 2400)).isEqualTo("숙소에서 2.4km 거리의 공원");
  }
}
