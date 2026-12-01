package com.trupass.core.domain.place.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlaceAreaNamesTest {

  @Test
  void 주소에서_행정_단위를_떼고_동네_이름을_뽑는다() {
    assertThat(PlaceAreaNames.townOf("東京都台東区上野６丁目３−１４")).contains("上野");
    assertThat(PlaceAreaNames.townOf("台東区東上野1-14-12")).contains("東上野");
    assertThat(PlaceAreaNames.townOf("上野 6丁目4-19")).contains("上野");
    assertThat(PlaceAreaNames.townOf("大阪府大阪市西区新町１丁目２９−１０")).contains("新町");
    assertThat(PlaceAreaNames.townOf("中央区地行")).contains("地行");
    assertThat(PlaceAreaNames.townOf("三反田町3丁目2-1")).contains("三反田町");
  }

  @Test
  void 구부터_적힌_주소에서_동네_첫_글자를_도도부현이나_시로_보지_않는다() {
    assertThat(PlaceAreaNames.townOf("渋谷区道玄坂2丁目29-1")).contains("道玄坂");
    assertThat(PlaceAreaNames.townOf("中央区道修町2丁目")).contains("道修町");
    assertThat(PlaceAreaNames.townOf("新宿区市谷田町1-1")).contains("市谷田町");
    assertThat(PlaceAreaNames.townOf("東京都新宿区市谷加賀町1-1")).contains("市谷加賀町");
    assertThat(PlaceAreaNames.townOf("福岡県福岡市中央区天神2丁目")).contains("天神");
  }

  @Test
  void 한자_숫자_丁目_앞에서_자른다() {
    assertThat(PlaceAreaNames.townOf("台東区上野三丁目")).contains("上野");
    assertThat(PlaceAreaNames.townOf("中央区八丁堀3丁目")).contains("八丁堀");
  }

  @Test
  void 영문_주소나_빈_주소는_쓰지_않는다() {
    assertThat(PlaceAreaNames.townOf("1 Chome-12-13 Higashiueno")).isEmpty();
    assertThat(PlaceAreaNames.townOf("Kego, 2 Chome−14−1")).isEmpty();
    assertThat(PlaceAreaNames.townOf(null)).isEmpty();
    assertThat(PlaceAreaNames.townOf("  ")).isEmpty();
  }

  @Test
  void 가까운_장소_주소에서_가장_많이_나온_동네를_고른다() {
    List<PlaceCandidate> candidates =
        List.of(
            candidate(10, "東京都台東区上野6丁目3-14"),
            candidate(20, "上野4丁目2-1"),
            candidate(30, "台東区東上野1-14-12"),
            candidate(40, "上野6-4-19"),
            candidate(50, "1 Chome-12-13 Higashiueno"));

    assertThat(PlaceAreaNames.nearestArea(candidates)).contains("上野");
  }

  @Test
  void 한_동네가_세_번도_안_나오면_정하지_않는다() {
    List<PlaceCandidate> candidates =
        List.of(candidate(10, "上野4丁目2-1"), candidate(20, "東上野1-1"), candidate(30, null));

    assertThat(PlaceAreaNames.nearestArea(candidates)).isEmpty();
  }

  private static PlaceCandidate candidate(double distance, String address) {
    return new PlaceCandidate(
        (long) distance,
        "s-" + (long) distance,
        "place",
        null,
        PlaceGroup.FOOD,
        "restaurant",
        35.71,
        139.77,
        distance,
        0.9,
        1,
        null,
        address);
  }
}
