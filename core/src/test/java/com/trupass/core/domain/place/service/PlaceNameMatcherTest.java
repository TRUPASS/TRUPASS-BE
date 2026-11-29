package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class PlaceNameMatcherTest {

  @Test
  void 전각_반각과_공백_문장부호를_맞춘다() {
    assertThat(PlaceNameMatcher.normalize("ＡＢＣ　Museum・東京")).isEqualTo("abcmuseum東京");
    assertThat(PlaceNameMatcher.normalize("「国立西洋美術館」へ")).isEqualTo("国立西洋美術館へ");
    assertThat(PlaceNameMatcher.normalize(null)).isEmpty();
  }

  @Test
  void 지점명을_뗀_이름과_영문_이름도_찾는_이름으로_쓴다() {
    assertThat(PlaceNameMatcher.keys("博多ラーメン長浜や 上野店", "Hakata Ramen Nagahamaya"))
        .containsExactly("博多ラーメン長浜や上野店", "博多ラーメン長浜や", "hakataramennagahamaya");
  }

  @Test
  void 너무_짧거나_일반_명사뿐인_이름은_쓰지_않는다() {
    assertThat(PlaceNameMatcher.keys("天正", null)).isEmpty(); // 한자 2자
    assertThat(PlaceNameMatcher.keys("公園", null)).isEmpty();
    assertThat(PlaceNameMatcher.keys("Cafe", "Park")).isEmpty();
    assertThat(PlaceNameMatcher.keys("Bar Q", null)).isEmpty(); // 영문 6자 미만
  }

  @Test
  void 표기를_맞춘_글에_이름이_들어_있으면_언급으로_본다() {
    List<String> keys = PlaceNameMatcher.keys("国立西洋美術館", "National Museum of Western Art");
    String text = PlaceNameMatcher.normalize("上野の「国立 西洋美術館」は ル・コルビュジエ 設計");

    assertThat(PlaceNameMatcher.mentioned(keys, text)).isTrue();
    assertThat(
            PlaceNameMatcher.mentioned(
                keys, PlaceNameMatcher.normalize("The National Museum of Western Art, Tokyo")))
        .isTrue();
    assertThat(PlaceNameMatcher.mentioned(keys, PlaceNameMatcher.normalize("東京都美術館"))).isFalse();
  }
}
