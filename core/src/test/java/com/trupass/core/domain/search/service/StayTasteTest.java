package com.trupass.core.domain.search.service;

import static com.trupass.core.domain.search.service.SearchFixtures.criteria;
import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.StayOffer;
import com.trupass.core.domain.user.entity.enums.TravelInterest;
import com.trupass.core.global.common.Money;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 숙소는 모두 지어낸 데이터다. */
class StayTasteTest {
  private static final StayOffer PLAIN = offer("시티 호텔", 3, "RO", false);
  private static final StayOffer BREAKFAST = offer("파크 호텔", 3, "BI", false);
  private static final StayOffer REFUNDABLE = offer("센트럴 호텔", 3, "RO", true);
  private static final StayOffer FIVE_STARS = offer("그랜드 팰리스", 5, "RO", false);
  private static final StayOffer RYOKAN = offer("숲 온천 료칸", 3, "RO", false);
  private static final StayOffer RESORT = offer("Ocean Resort & Spa", 3, "RO", false);
  private static final StayOffer HOSTEL = offer("Central Backpackers", 1, "RO", false);
  private static final List<StayOffer> ALL =
      List.of(PLAIN, BREAKFAST, REFUNDABLE, FIVE_STARS, RYOKAN, RESORT, HOSTEL);

  @ParameterizedTest
  @CsvSource({
    "조식 포함, 파크 호텔",
    "아침 식사 제공, 파크 호텔",
    "환불 가능, 센트럴 호텔",
    "무료 취소 가능, 센트럴 호텔",
    "취소 수수료 없는 곳, 센트럴 호텔",
    "4성급 이상, 그랜드 팰리스",
    "5성급, 그랜드 팰리스",
    "4~5성급, 그랜드 팰리스",
    "고급 호텔, 그랜드 팰리스",
    "료칸, 숲 온천 료칸",
    "온천 료칸, 숲 온천 료칸",
    "리조트, Ocean Resort & Spa",
    "스파, Ocean Resort & Spa",
    "저렴한 호스텔, Central Backpackers",
    "호스텔 말고 료칸, 숲 온천 료칸",
  })
  void 숙소_조건_문구를_읽어_맞는_숙소만_고른다(String preference, String expected) {
    assertThat(pick(preference)).extracting(StayOffer::name).containsExactly(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"역 근처", "조식 없어도 됨", "호스텔은 싫어요", "리조트 제외", "3성급 이하", "깨끗한 방"})
  void 확인할_수_없거나_바라지_않는_조건은_취향으로_보지_않는다(String preference) {
    assertThat(pick(preference)).isEmpty();
  }

  @Test
  void 여행_목적에서는_숙소_유형만_읽는다() {
    assertThat(taste(List.of(), "부모님과 온천 여행", List.of()).pick(ALL, Function.identity(), 5))
        .containsExactly(RYOKAN);
    assertThat(taste(List.of(), "항공 취소 걱정 없는 조식 여행", List.of()).pick(ALL, Function.identity(), 5))
        .isEmpty();
  }

  @Test
  void 말한_조건이_관심사보다_먼저다() {
    StayTaste taste = taste(List.of("호스텔"), null, List.of(TravelInterest.RELAXATION));

    assertThat(taste.pick(ALL, Function.identity(), 5)).containsExactly(HOSTEL, RYOKAN, RESORT);
    assertThat(taste.pick(ALL, Function.identity(), 1)).containsExactly(HOSTEL);
  }

  @Test
  void 휴양이_아닌_관심사와_비어_있는_성향은_숙소를_고르지_않는다() {
    assertThat(
            taste(List.of(), null, List.of(TravelInterest.FOOD, TravelInterest.SHOPPING))
                .pick(ALL, Function.identity(), 5))
        .isEmpty();
    assertThat(taste(List.of(), null, null).pick(ALL, Function.identity(), 5)).isEmpty();
    assertThat(StayTaste.NONE.pick(ALL, Function.identity(), 5)).isEmpty();
  }

  @Test
  void 여러_조건을_모두_채우는_곳이_먼저고_조건마다_하나씩은_들어간다() {
    StayOffer both = offer("베이 호텔", 3, "BI", true);
    List<StayOffer> choices =
        List.of(
            offer("조식 1", 3, "BI", false),
            offer("조식 2", 3, "BI", false),
            offer("조식 3", 3, "BI", false),
            RYOKAN,
            both);

    assertThat(
            taste(List.of("조식 포함", "환불 가능", "료칸"), null, List.of())
                .pick(choices, Function.identity(), 3))
        .extracting(StayOffer::name)
        .containsExactly("베이 호텔", "숲 온천 료칸", "조식 1");
  }

  @Test
  void 영어_이름은_낱말_단위로_찾는다() {
    StayOffer space = offer("Space Hotel", 3, "RO", false);

    assertThat(taste(List.of("스파"), null, List.of()).pick(List.of(space), Function.identity(), 5))
        .isEmpty();
  }

  private static List<StayOffer> pick(String preference) {
    return taste(List.of(preference), null, List.of()).pick(ALL, Function.identity(), 5);
  }

  private static StayTaste taste(
      List<String> preferences, String purpose, List<TravelInterest> interests) {
    SearchCriteria base = criteria();
    return StayTaste.of(
        new SearchCriteria(
            base.origin(),
            base.destination(),
            base.departureDate(),
            base.returnDate(),
            base.adults(),
            null,
            null,
            null,
            null,
            null,
            purpose,
            null,
            null,
            preferences,
            List.of()),
        interests);
  }

  static StayOffer offer(String name, int stars, String board, boolean refundable) {
    return new StayOffer(
        "LITEAPI_SANDBOX",
        name,
        "offer_" + name,
        name,
        stars,
        8.0,
        100,
        null,
        null,
        null,
        "Double Room",
        board,
        "BI".equals(board) ? "Breakfast Included" : "Room Only",
        refundable,
        true,
        Money.krw(100_000),
        null,
        null);
  }
}
