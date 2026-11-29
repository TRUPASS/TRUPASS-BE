package com.trupass.core.domain.place.service;

import java.util.Map;

/**
 * Overture 세부 분류마다 여행자가 찾아갈 만한 정도를 더하거나 뺀다. 같은 묶음 안에서 동네 공원·예배당보다 미술관·전망대가 앞에 오게 한다.
 *
 * <p>Overture 분류는 틀린 경우가 있어(쿠시다 신사가 {@code christian_place_of_worship}) 빼지 않고 점수만 낮춘다. 웹 근거에 이름이
 * 나오면 그 점수가 이 값보다 크다.
 */
final class PlaceCategoryWeights {
  private static final Map<String, Double> WEIGHTS =
      Map.ofEntries(
          // 명소
          Map.entry("museum", 0.4),
          Map.entry("art_museum", 0.4),
          Map.entry("history_museum", 0.4),
          Map.entry("science_museum", 0.4),
          Map.entry("amusement_park", 0.4),
          Map.entry("aquarium", 0.4),
          Map.entry("zoo", 0.4),
          Map.entry("botanical_garden", 0.4),
          Map.entry("observatory", 0.4),
          Map.entry("historic_site", 0.3),
          Map.entry("monument", 0.3),
          Map.entry("hot_springs", 0.3),
          Map.entry("castle", 0.4),
          Map.entry("landmark_and_historical_building", 0.3),
          Map.entry("buddhist_place_of_worship", 0.2),
          Map.entry("shinto_shrine", 0.3),
          Map.entry("theatre_venue", 0.2),
          Map.entry("cultural_center", 0.2),
          Map.entry("beach", 0.2),
          Map.entry("mountain", 0.2),
          Map.entry("lake", 0.2),
          Map.entry("park", 0.1),
          Map.entry("christian_place_of_worship", -0.2),
          Map.entry("roman_catholic_place_of_worship", -0.1),
          Map.entry("music_venue", -0.2),
          Map.entry("event_venue", -0.2),
          Map.entry("auditorium", -0.2),
          Map.entry("fairgrounds", -0.2),
          // 쇼핑
          Map.entry("shopping_mall", 0.3),
          Map.entry("department_store", 0.3),
          Map.entry("discount_store", 0.2),
          Map.entry("souvenir_store", 0.2),
          Map.entry("market", 0.2),
          Map.entry("farmers_market", 0.2),
          Map.entry("drugstore", 0.1),
          Map.entry("pharmacy", 0.1),
          // 음식점: 요청이 없으면 식사할 곳을 술집보다 앞에 둔다(이자카야 sake_bar는 그대로).
          Map.entry("fast_food_restaurant", -0.2),
          Map.entry("food_court", -0.1),
          Map.entry("bar", -0.15),
          Map.entry("cocktail_bar", -0.15),
          Map.entry("wine_bar", -0.15),
          Map.entry("whiskey_bar", -0.15),
          Map.entry("beer_bar", -0.15),
          Map.entry("pub", -0.15),
          Map.entry("lounge", -0.15),
          Map.entry("hookah_bar", -0.2),
          Map.entry("sports_bar", -0.15),
          Map.entry("gay_bar", -0.15));

  private PlaceCategoryWeights() {}

  static double of(String category) {
    return category == null ? 0 : WEIGHTS.getOrDefault(category, 0.0);
  }
}
