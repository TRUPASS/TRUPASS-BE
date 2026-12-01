package com.trupass.core.domain.place.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 요청 문장의 한국어 낱말을 Overture 세부 분류로 잇는 고정 표. "미술관과 건축물 탐방" → 미술관({@code art_museum}, {@code museum}),
 * 건축(유적·기념물·미술관).
 *
 * <p>LLM이 요청을 해석하기 전의 기본값이다. 다음 단계에서 agent가 요청을 구절로 나누고 분류·검색어를 정하면 이 표는 그 보조로만 쓴다.
 *
 * <ul>
 *   <li>요청 문장은 긴 낱말부터 찾고 찾은 구간을 지운 뒤 다음 낱말을 찾는다("놀이공원"을 찾으면 "공원"은 다시 잡지 않는다).
 *   <li>낱말이 든 지명(신사이바시)은 먼저 지운다.
 *   <li>분류는 {@code _}로 나뉜 조각 단위로 맞춘다({@code bar}는 {@code sake_bar}에는 맞고 {@code
 *       barbecue_restaurant}에는 맞지 않는다). {@code =}로 시작하는 조각은 분류 이름 전체가 같아야 맞는다({@code =park}는 {@code
 *       amusement_park}에 맞지 않는다).
 * </ul>
 */
final class PlaceRequestKeywords {

  /**
   * 요청에서 찾은 낱말 하나.
   *
   * @param word 요청에 들어 있던 낱말(화면의 "요청: 미술관").
   * @param japanese 일본어 검색어에 넣을 말(美術館). 일본어 글에는 일본어 장소 이름이 나와서 이름 대조가 된다.
   * @param english 일본 밖 도시의 영어 검색어에 넣을 말(art museum). 그 도시 장소 데이터의 이름은 대개 현지어·영어다.
   * @param categoryTokens 이 낱말과 맞는 분류 조각. 장소 분류에 하나라도 맞으면 맞는다.
   */
  record Keyword(String word, String japanese, String english, List<String> categoryTokens) {

    boolean matches(String category) {
      if (category == null) {
        return false;
      }
      String lower = category.toLowerCase(Locale.ROOT);
      String bounded = "_" + lower + "_";
      for (String token : categoryTokens) {
        if (token.startsWith("=")
            ? lower.equals(token.substring(1))
            : bounded.contains("_" + token + "_")) {
          return true;
        }
      }
      return false;
    }
  }

  private static final Map<String, Keyword> TABLE = new LinkedHashMap<>();

  /** 요청 낱말이 들어 있지만 그 뜻이 아닌 지명. 대조하기 전에 지운다. */
  private static final List<String> PLACE_NAMES = List.of("신사이바시", "신사바시");

  static {
    put("미술관", "美術館", "art museum", "art_museum", "art_gallery", "=museum");
    put("박물관", "博物館", "museum", "museum");
    put("갤러리", "ギャラリー", "art gallery", "art_gallery", "art_museum");
    put("건축", "建築", "architecture", "historic", "monument", "landmark", "museum", "castle");
    put("유적", "史跡", "historic site", "historic", "monument", "castle");
    put("역사", "歴史", "history", "historic", "history_museum", "monument", "castle");
    put("신사", "神社", "shrine", "shinto", "shrine");
    put("사찰", "寺", "temple", "buddhist_place_of_worship", "temple");
    put("공원", "公園", "park", "=park", "botanical_garden", "japanese_garden", "=garden");
    put("정원", "庭園", "garden", "botanical_garden", "japanese_garden", "=garden");
    put("야경", "夜景", "night view", "observatory", "observation", "tower", "viewpoint", "lookout");
    put(
        "전망",
        "展望台",
        "observation deck",
        "observatory",
        "observation",
        "tower",
        "viewpoint",
        "lookout");
    put("온천", "温泉", "hot spring", "hot_springs", "onsen", "public_bath");
    put("수족관", "水族館", "aquarium", "aquarium");
    put("동물원", "動物園", "zoo", "zoo");
    put("테마파크", "テーマパーク", "theme park", "amusement_park", "theme_park");
    put("놀이공원", "遊園地", "amusement park", "amusement_park", "theme_park");
    put("공연", "劇場", "live show", "theatre", "music_venue", "jazz");
    put("백화점", "百貨店", "department store", "department_store");
    put(
        "쇼핑",
        "ショッピング",
        "shopping",
        "shopping_mall",
        "department_store",
        "discount_store",
        "=shopping");
    put("시장", "市場", "market", "market");
    put("기념품", "お土産", "souvenir", "souvenir", "gift_shop");
    put("드럭스토어", "ドラッグストア", "drugstore", "drugstore", "pharmacy");
    put("빈티지", "古着", "vintage", "second_hand", "antique", "vintage");
    put("구제", "古着", "thrift store", "second_hand");
    put("서점", "書店", "bookstore", "bookstore");
    put("피규어", "フィギュア", "figure shop", "hobby", "toy", "comic");
    put("애니", "アニメ", "anime", "hobby", "comic", "video_game");
    put("라멘", "ラーメン", "ramen", "ramen");
    put("라면", "ラーメン", "noodles", "ramen");
    put("스시", "寿司", "sushi", "sushi");
    put("초밥", "寿司", "sushi", "sushi");
    put("카페", "カフェ", "cafe", "cafe", "coffee", "tea_room");
    put("커피", "コーヒー", "coffee", "coffee", "cafe");
    put("디저트", "スイーツ", "dessert", "dessert", "bakery", "chocolatier", "ice_cream", "patisserie");
    put("빵", "パン", "bakery", "bakery");
    put("이자카야", "居酒屋", "izakaya", "sake_bar", "izakaya", "=pub");
    put("술집", "居酒屋", "bar", "bar", "pub");
    put("야키니쿠", "焼肉", "yakiniku", "barbecue", "yakiniku");
    put("고기", "焼肉", "bbq", "barbecue", "steakhouse");
    put("해산물", "海鮮", "seafood", "seafood", "sushi");
    put("한식", "韓国料理", "korean food", "korean");
    put("중식", "中華", "chinese food", "chinese", "dim_sum");
    put("양식당", "洋食", "western restaurant", "italian", "french", "european", "bistro");
    put("이탈리안", "イタリアン", "italian", "italian");
    put("프렌치", "フレンチ", "french", "french");
    put("채식", "ベジタリアン", "vegetarian", "vegetarian", "vegan");
    put("비건", "ヴィーガン", "vegan", "vegan", "vegetarian");
  }

  private PlaceRequestKeywords() {}

  private static void put(String word, String japanese, String english, String... tokens) {
    TABLE.put(word, new Keyword(word, japanese, english, List.of(tokens)));
  }

  /** 요청 문장에 들어 있는 낱말들(요청에 나온 순서). 없으면 빈 목록. */
  static List<Keyword> match(String request) {
    if (request == null || request.isBlank()) {
      return List.of();
    }
    String text = request;
    for (String placeName : PLACE_NAMES) {
      text = text.replace(placeName, " ".repeat(placeName.length()));
    }
    List<String> longestFirst = new ArrayList<>(TABLE.keySet());
    longestFirst.sort(Comparator.comparingInt(String::length).reversed());
    Map<Integer, Keyword> byPosition = new TreeMap<>();
    for (String word : longestFirst) {
      int at = text.indexOf(word);
      if (at < 0) {
        continue;
      }
      byPosition.put(at, TABLE.get(word));
      text = text.replace(word, " ".repeat(word.length()));
    }
    return new ArrayList<>(byPosition.values());
  }
}
