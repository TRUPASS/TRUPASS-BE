package com.trupass.core.domain.place.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 요청 문장의 한국어 낱말을 Overture 세부 분류로 잇는 고정 표. "미술관과 건축물 탐방" → 미술관({@code art_museum}, {@code museum}),
 * 건축(유적·기념물·미술관).
 *
 * <p>LLM이 요청을 해석하기 전의 기본값이다. 다음 단계에서 agent가 요청을 구절로 나누고 분류·검색어를 정하면 이 표는 그 보조로만 쓴다.
 */
final class PlaceRequestKeywords {

  /**
   * 요청에서 찾은 낱말 하나.
   *
   * @param word 요청에 들어 있던 낱말(화면의 "요청: 미술관").
   * @param japanese 일본어 검색어에 넣을 말(美術館). 일본어 글에는 일본어 장소 이름이 나와서 이름 대조가 된다.
   * @param categoryTokens 이 낱말과 맞는 분류 이름 조각. 장소 분류에 하나라도 들어 있으면 맞는다.
   */
  record Keyword(String word, String japanese, List<String> categoryTokens) {

    boolean matches(String category) {
      if (category == null) {
        return false;
      }
      String lower = category.toLowerCase(Locale.ROOT);
      return categoryTokens.stream().anyMatch(lower::contains);
    }
  }

  // 넣은 순서대로 찾는다. 긴 낱말을 앞에 둔다(박물관이 "물관"보다 먼저 같은 식).
  private static final Map<String, Keyword> TABLE = new LinkedHashMap<>();

  static {
    put("미술관", "美術館", "art_museum", "museum", "art_gallery");
    put("박물관", "博物館", "museum");
    put("갤러리", "ギャラリー", "art_gallery", "art_museum");
    put("건축", "建築", "historic", "monument", "landmark", "museum", "castle");
    put("유적", "史跡", "historic", "monument", "castle");
    put("역사", "歴史", "historic", "history_museum", "monument", "castle");
    put("신사", "神社", "shinto", "shrine", "place_of_worship");
    put("사찰", "寺", "buddhist", "temple", "place_of_worship");
    put("공원", "公園", "park", "botanical_garden", "garden");
    put("정원", "庭園", "botanical_garden", "garden");
    put("야경", "夜景", "observ", "tower", "viewpoint");
    put("전망", "展望台", "observ", "tower", "viewpoint");
    put("온천", "温泉", "hot_spring", "onsen", "bath");
    put("수족관", "水族館", "aquarium");
    put("동물원", "動物園", "zoo");
    put("테마파크", "テーマパーク", "amusement", "theme");
    put("놀이공원", "遊園地", "amusement", "theme");
    put("공연", "劇場", "theatre", "music_venue", "jazz");
    put("백화점", "百貨店", "department_store");
    put("쇼핑", "ショッピング", "shopping_mall", "department_store", "discount_store", "shopping");
    put("시장", "市場", "market");
    put("기념품", "お土産", "souvenir", "gift_shop");
    put("드럭스토어", "ドラッグストア", "drugstore", "pharmacy");
    put("빈티지", "古着", "second_hand", "antique", "vintage");
    put("구제", "古着", "second_hand");
    put("서점", "書店", "bookstore");
    put("피규어", "フィギュア", "hobby", "toy", "comic");
    put("애니", "アニメ", "hobby", "comic", "video_game");
    put("라멘", "ラーメン", "ramen");
    put("라면", "ラーメン", "ramen");
    put("스시", "寿司", "sushi");
    put("초밥", "寿司", "sushi");
    put("카페", "カフェ", "cafe", "coffee", "tea_room");
    put("커피", "コーヒー", "coffee", "cafe");
    put("디저트", "スイーツ", "dessert", "bakery", "chocolatier", "ice_cream", "patisserie");
    put("빵", "パン", "bakery");
    put("이자카야", "居酒屋", "sake_bar", "pub", "izakaya");
    put("술집", "居酒屋", "bar", "pub", "sake_bar");
    put("야키니쿠", "焼肉", "barbecue", "yakiniku");
    put("고기", "焼肉", "barbecue", "steakhouse");
    put("해산물", "海鮮", "seafood", "sushi");
    put("한식", "韓国料理", "korean_restaurant");
    put("중식", "中華", "chinese_restaurant", "dim_sum");
    put("양식", "洋食", "italian", "french", "european", "bistro");
    put("채식", "ベジタリアン", "vegetarian", "vegan");
    put("비건", "ヴィーガン", "vegan", "vegetarian");
  }

  private PlaceRequestKeywords() {}

  private static void put(String word, String japanese, String... tokens) {
    TABLE.put(word, new Keyword(word, japanese, List.of(tokens)));
  }

  /** 요청 문장에 들어 있는 낱말들. 없으면 빈 목록. */
  static List<Keyword> match(String request) {
    if (request == null || request.isBlank()) {
      return List.of();
    }
    List<Keyword> found = new ArrayList<>();
    TABLE.forEach((word, keyword) -> {
      if (request.contains(word)) {
        found.add(keyword);
      }
    });
    return found;
  }
}
