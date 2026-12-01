package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlaceNameMatcherTest {

  @Test
  void 전각_반각과_공백_문장부호를_맞춘다() {
    assertThat(PlaceNameMatcher.normalize("ＡＢＣ　Museum・東京")).isEqualTo("abcmuseum東京");
    assertThat(PlaceNameMatcher.normalize("「国立西洋美術館」へ")).isEqualTo("国立西洋美術館へ");
    assertThat(PlaceNameMatcher.normalize("Ueno—Royal Museum")).isEqualTo("uenoroyalmuseum");
    assertThat(PlaceNameMatcher.normalize("“上野”〜公園｜Ueno")).isEqualTo("上野公園ueno");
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

  @Test
  void 베트남어_성조를_떼고_맞춘다() {
    List<String> keys = PlaceNameMatcher.keys("Cầu Rồng", "Dragon Bridge");

    assertThat(keys).containsExactly("caurong", "dragonbridge");
    assertThat(PlaceNameMatcher.mentioned(keys, PlaceNameMatcher.normalize("Cau Rong Da Nang")))
        .isTrue();
    assertThat(PlaceNameMatcher.normalize("Ngũ Hành Sơn · Đà Nẵng")).isEqualTo("nguhanhsondanang");
    assertThat(PlaceNameMatcher.normalize("Café")).isEqualTo("cafe");
  }

  @Test
  void 가나_탁점과_한글은_그대로_둔다() {
    assertThat(PlaceNameMatcher.normalize("ガーデン ぷりん")).isEqualTo("ガーデンぷりん");
    assertThat(PlaceNameMatcher.normalize("다낭 용다리")).isEqualTo("다낭용다리");
    assertThat(PlaceNameMatcher.keys("ばんどう太郎", null)).containsExactly("ばんどう太郎");
  }

  @Test
  void 영어와_베트남어_일반_명사만으로_된_이름은_쓰지_않는다() {
    assertThat(PlaceNameMatcher.keys("Seafood", "Coffee")).isEmpty();
    assertThat(PlaceNameMatcher.keys("Massage", "Homestay")).isEmpty();
    assertThat(PlaceNameMatcher.keys("Seafood Restaurant", "Beach Bar")).isEmpty();
    assertThat(PlaceNameMatcher.keys("Nhà Hàng Hải Sản", "Chợ Đêm")).isEmpty();
    assertThat(PlaceNameMatcher.keys("Quán Cà Phê", null)).isEmpty();
    // 고유한 낱말이 하나라도 있으면 쓴다
    assertThat(PlaceNameMatcher.keys("Chợ Hàn", "Han Market"))
        .containsExactly("chohan", "hanmarket");
    assertThat(PlaceNameMatcher.keys("Bánh Mì Phượng", null)).containsExactly("banhmiphuong");
  }

  @Test
  void 멀리_떨어진_여러_지점이_함께_쓰는_체인_이름은_대조에_쓰지_않는다() {
    PlaceCandidate park = candidate("スターバックス コーヒー 上野恩賜公園店", 35.7150, 139.7730);
    PlaceCandidate atre = candidate("スターバックス コーヒー アトレ上野店", 35.7139, 139.7770);
    PlaceCandidate okachimachi = candidate("スターバックス コーヒー 御徒町店", 35.7075, 139.7745);
    // 같은 장소가 출처마다 따로 들어온 것(300m 안)은 그대로 쓴다
    PlaceCandidate museumA = candidate("国立西洋美術館", 35.71540, 139.77580);
    PlaceCandidate museumB = candidate("国立西洋美術館", 35.71545, 139.77585);

    var ambiguous =
        PlaceNameMatcher.ambiguousKeys(List.of(park, atre, okachimachi, museumA, museumB));

    assertThat(ambiguous).contains("スターバックスコーヒー").doesNotContain("国立西洋美術館");
    // 지점명까지 든 이름은 지점마다 달라서 그대로 쓴다
    assertThat(ambiguous).doesNotContain("スターバックスコーヒー上野恩賜公園店");
  }

  private static PlaceCandidate candidate(String name, double lat, double lon) {
    return new PlaceCandidate(
        (long) name.hashCode(),
        "s-" + (long) name.hashCode(),
        name,
        null,
        PlaceGroup.FOOD,
        "coffee_shop",
        lat,
        lon,
        100,
        0.9,
        1,
        null,
        null);
  }
}
