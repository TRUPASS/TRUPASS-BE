package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import com.trupass.core.domain.place.service.PlaceRanker.RankedPlace;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlaceRankerTest {

  @Test
  void 점수를_항목별로_나눠_매긴다() {
    PlaceCandidate museum =
        place(1, "国立西洋美術館", PlaceGroup.SIGHT, "art_museum", 35.7154, 139.7758, 500, 0.9, 2, true);

    RankedPlace ranked = PlaceRanker.rank(museum, 2000, List.of(1, 2, 3, 4), true, List.of("미술관"));

    assertThat(ranked.score().base()).isEqualTo(1.15); // 0.9 + 출처 1개 더 0.15 + 웹사이트 0.1
    assertThat(ranked.score().category()).isEqualTo(0.4);
    assertThat(ranked.score().proximity()).isEqualTo(0.225); // 0.3 × (1 - 500/2000)
    assertThat(ranked.score().evidence()).isEqualTo(1.5); // 4건이어도 3건까지만
    assertThat(ranked.score().keyword()).isEqualTo(0.5);
    assertThat(ranked.score().total()).isEqualTo(3.775);
  }

  @Test
  void 비슷한_장소라면_웹_근거에_이름이_나온_곳이_더_가까운_곳보다_앞선다() {
    RankedPlace quiet =
        PlaceRanker.rank(
            place(1, "静かな店", PlaceGroup.FOOD, "japanese_restaurant", 0, 0, 100, 0.95, 1, true),
            600,
            List.of(),
            false,
            List.of());
    RankedPlace famous =
        PlaceRanker.rank(
            place(2, "有名な店", PlaceGroup.FOOD, "ramen_restaurant", 0, 0, 300, 0.9, 1, false),
            600,
            List.of(5),
            false,
            List.of());

    assertThat(PlaceRanker.sortAndDedupe(List.of(quiet, famous)))
        .extracting(r -> r.place().id())
        .containsExactly(2L, 1L);
  }

  @Test
  void 같은_이름이_가까이_있으면_점수_낮은_쪽을_뺀다() {
    RankedPlace a =
        PlaceRanker.rank(
            place(1, "福岡タワー", PlaceGroup.SIGHT, "monument", 33.5933, 130.3515, 100, 0.77, 1, true),
            2000,
            List.of(),
            false,
            List.of());
    RankedPlace b =
        PlaceRanker.rank(
            place(
                2,
                "福岡タワー",
                PlaceGroup.SIGHT,
                "historic_site",
                33.5935,
                130.3516,
                110,
                0.73,
                1,
                false),
            2000,
            List.of(),
            false,
            List.of());

    assertThat(PlaceRanker.sortAndDedupe(List.of(b, a)))
        .extracting(r -> r.place().id())
        .containsExactly(1L);
  }

  @Test
  void 명소는_이름이_달라도_같은_분류가_붙어_있으면_하나로_본다() {
    RankedPlace japanese =
        PlaceRanker.rank(
            place(
                1,
                "上野の森美術館",
                PlaceGroup.SIGHT,
                "art_museum",
                35.71230,
                139.77440,
                402,
                0.95,
                2,
                true),
            2000,
            List.of(),
            false,
            List.of());
    RankedPlace english =
        PlaceRanker.rank(
            place(
                2,
                "The Ueno Royal Museum",
                PlaceGroup.SIGHT,
                "art_museum",
                35.71240,
                139.77450,
                401,
                0.9,
                1,
                false),
            2000,
            List.of(),
            false,
            List.of());

    assertThat(PlaceRanker.sortAndDedupe(List.of(japanese, english)))
        .extracting(r -> r.place().id())
        .containsExactly(1L);
  }

  @Test
  void 쇼핑몰은_역_안에_서로_붙어_있어도_이름이_다르면_둘_다_남긴다() {
    RankedPlace ecute =
        PlaceRanker.rank(
            place(
                1,
                "エキュート上野",
                PlaceGroup.SHOPPING,
                "shopping_mall",
                35.7138,
                139.7770,
                256,
                0.9,
                1,
                true),
            2000,
            List.of(),
            false,
            List.of());
    RankedPlace atre =
        PlaceRanker.rank(
            place(
                2,
                "アトレ上野",
                PlaceGroup.SHOPPING,
                "shopping_mall",
                35.7140,
                139.7768,
                285,
                0.9,
                1,
                false),
            2000,
            List.of(),
            false,
            List.of());

    assertThat(PlaceRanker.sortAndDedupe(List.of(ecute, atre))).hasSize(2);
  }

  @Test
  void 음식점은_같은_건물에_여러_가게가_있어서_이름이_다르면_둘_다_남긴다() {
    RankedPlace first =
        PlaceRanker.rank(
            place(
                1,
                "一蘭 上野店",
                PlaceGroup.FOOD,
                "ramen_restaurant",
                35.7120,
                139.7790,
                50,
                0.9,
                1,
                false),
            600,
            List.of(),
            false,
            List.of());
    RankedPlace second =
        PlaceRanker.rank(
            place(
                2,
                "らーめん 二郎",
                PlaceGroup.FOOD,
                "ramen_restaurant",
                35.7120,
                139.7790,
                50,
                0.9,
                1,
                false),
            600,
            List.of(),
            false,
            List.of());

    assertThat(PlaceRanker.sortAndDedupe(List.of(first, second))).hasSize(2);
  }

  @Test
  void 분류_가중치는_예배당과_술집을_낮추고_미술관과_쇼핑몰을_높인다() {
    assertThat(PlaceCategoryWeights.of("art_museum")).isPositive();
    assertThat(PlaceCategoryWeights.of("shopping_mall")).isPositive();
    assertThat(PlaceCategoryWeights.of("christian_place_of_worship")).isNegative();
    assertThat(PlaceCategoryWeights.of("cocktail_bar")).isNegative();
    assertThat(PlaceCategoryWeights.of("japanese_restaurant")).isZero();
    assertThat(PlaceCategoryWeights.of(null)).isZero();
  }

  private static PlaceCandidate place(
      long id,
      String name,
      PlaceGroup group,
      String category,
      double lat,
      double lon,
      double distance,
      double confidence,
      int sources,
      boolean website) {
    return new PlaceCandidate(
        id,
        "s-" + id,
        name,
        null,
        group,
        category,
        lat,
        lon,
        distance,
        confidence,
        sources,
        website ? "https://example.com" : null,
        null);
  }
}
