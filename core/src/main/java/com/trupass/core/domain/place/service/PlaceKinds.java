package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.entity.enums.PlaceGroup;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * AI 장소 선정을 못 쓸 때(꺼져 있거나 실패) 화면에 보여 줄 종류 이름과 한 줄 설명을 규칙으로 만든다.
 *
 * <p>종류 이름은 Overture 분류를 한국어로 옮긴 표다. 도쿄·오사카·후쿠오카 데이터에서 많이 나오는 분류를 넣었고, 표에 없으면 묶음 이름(명소 · 음식점 · 가게)을
 * 쓴다. Overture는 신사를 교회({@code christian_place_of_worship})로 잘못 분류하기도 해서, 이름에 神社·寺가 있으면 이름을 믿는다.
 */
final class PlaceKinds {
  /** 이름에 이 글자가 있으면 신사다(東照宮, 稲荷神社, 明治神宮, 出雲大社). */
  private static final Pattern SHRINE = Pattern.compile("神社|神宮|大社|稲荷|天満宮|八幡宮|東照宮");

  /** 이름이 이 글자로 끝나면(지점·괄호 표기 앞) 절이다(浅草寺, 寛永寺, 増上寺). */
  private static final Pattern TEMPLE = Pattern.compile("寺(\\s|$|[(（])");

  /** 종류 설명에 도보 시간 대신 거리를 쓰는 기준(분). */
  private static final int WALK_TEXT_MAX_MINUTES = 20;

  private static final Map<String, String> LABELS =
      Map.ofEntries(
          // 명소
          Map.entry("park", "공원"),
          Map.entry("national_park", "국립공원"),
          Map.entry("garden", "정원"),
          Map.entry("botanical_garden", "식물원"),
          Map.entry("historic_site", "사적지"),
          Map.entry("landmark_and_historical_building", "명소"),
          Map.entry("monument", "기념비"),
          Map.entry("castle", "성"),
          Map.entry("bridge", "다리"),
          Map.entry("tower", "타워"),
          Map.entry("observatory", "전망대"),
          Map.entry("buddhist_place_of_worship", "절"),
          Map.entry("buddhist_temple", "절"),
          Map.entry("temple", "사원"),
          Map.entry("shrine", "신사"),
          Map.entry("shinto_shrine", "신사"),
          Map.entry("christian_place_of_worship", "교회"),
          Map.entry("roman_catholic_place_of_worship", "성당"),
          Map.entry("museum", "박물관"),
          Map.entry("art_museum", "미술관"),
          Map.entry("history_museum", "역사박물관"),
          Map.entry("science_museum", "과학관"),
          Map.entry("planetarium", "천문관"),
          Map.entry("art_gallery", "갤러리"),
          Map.entry("zoo", "동물원"),
          Map.entry("aquarium", "수족관"),
          Map.entry("amusement_park", "놀이공원"),
          Map.entry("theme_park", "테마파크"),
          Map.entry("water_park", "워터파크"),
          Map.entry("hot_springs", "온천"),
          Map.entry("beach", "해변"),
          Map.entry("mountain", "산"),
          Map.entry("lake", "호수"),
          Map.entry("river", "강"),
          Map.entry("canal", "운하"),
          Map.entry("pier", "부두"),
          Map.entry("marina", "마리나"),
          Map.entry("hiking_trail", "산책로"),
          Map.entry("plaza", "광장"),
          Map.entry("arts_and_entertainment", "문화 시설"),
          Map.entry("cultural_center", "문화센터"),
          Map.entry("music_venue", "공연장"),
          Map.entry("performing_arts_venue", "공연장"),
          Map.entry("theatre_venue", "극장"),
          Map.entry("jazz_and_blues_venue", "재즈 클럽"),
          Map.entry("comedy_club", "코미디 클럽"),
          Map.entry("auditorium", "강당"),
          Map.entry("event_venue", "행사장"),
          Map.entry("fairgrounds", "행사장"),
          Map.entry("exhibition_and_trade_fair_venue", "전시장"),
          Map.entry("stadium_arena", "경기장"),
          Map.entry("baseball_stadium", "야구장"),
          Map.entry("soccer_stadium", "축구장"),
          Map.entry("track_stadium", "경기장"),
          // 음식점
          Map.entry("restaurant", "음식점"),
          Map.entry("food_and_drink", "음식점"),
          Map.entry("diner", "식당"),
          Map.entry("japanese_restaurant", "일식당"),
          Map.entry("sushi_restaurant", "스시집"),
          Map.entry("ramen_restaurant", "라멘집"),
          Map.entry("noodles_restaurant", "면 요리집"),
          Map.entry("udon_restaurant", "우동집"),
          Map.entry("tempura_restaurant", "튀김집"),
          Map.entry("izakaya", "이자카야"),
          Map.entry("sake_bar", "이자카야"),
          Map.entry("barbecue_restaurant", "고깃집"),
          Map.entry("steakhouse", "스테이크하우스"),
          Map.entry("seafood_restaurant", "해산물 음식점"),
          Map.entry("chicken_restaurant", "닭 요리집"),
          Map.entry("chinese_restaurant", "중식당"),
          Map.entry("korean_restaurant", "한식당"),
          Map.entry("taiwanese_restaurant", "대만 음식점"),
          Map.entry("thai_restaurant", "태국 음식점"),
          Map.entry("vietnamese_restaurant", "베트남 음식점"),
          Map.entry("indian_restaurant", "인도 음식점"),
          Map.entry("asian_restaurant", "아시아 음식점"),
          Map.entry("italian_restaurant", "이탈리아 음식점"),
          Map.entry("french_restaurant", "프랑스 음식점"),
          Map.entry("spanish_restaurant", "스페인 음식점"),
          Map.entry("pizza_restaurant", "피자집"),
          Map.entry("burger_restaurant", "버거집"),
          Map.entry("sandwich_shop", "샌드위치 가게"),
          Map.entry("fast_food_restaurant", "패스트푸드점"),
          Map.entry("bar_and_grill_restaurant", "그릴 레스토랑"),
          Map.entry("theme_restaurant", "테마 레스토랑"),
          Map.entry("bar", "바"),
          Map.entry("pub", "펍"),
          Map.entry("cocktail_bar", "칵테일 바"),
          Map.entry("wine_bar", "와인 바"),
          Map.entry("beer_bar", "맥주 바"),
          Map.entry("hookah_bar", "시샤 바"),
          Map.entry("lounge", "라운지"),
          Map.entry("cafe", "카페"),
          Map.entry("coffee_shop", "커피숍"),
          Map.entry("tea_room", "찻집"),
          Map.entry("bubble_tea_shop", "버블티 가게"),
          Map.entry("smoothie_juice_bar", "주스 가게"),
          Map.entry("bakery", "빵집"),
          Map.entry("dessert_shop", "디저트 가게"),
          Map.entry("ice_cream_shop", "아이스크림 가게"),
          Map.entry("chocolatier", "초콜릿 가게"),
          Map.entry("candy_store", "과자 가게"),
          Map.entry("delicatessen", "델리"),
          // 쇼핑
          Map.entry("shopping", "상점"),
          Map.entry("shopping_mall", "쇼핑몰"),
          Map.entry("shopping_center", "쇼핑몰"),
          Map.entry("department_store", "백화점"),
          Map.entry("discount_store", "할인점"),
          Map.entry("outlet_store", "아울렛"),
          Map.entry("farmers_market", "시장"),
          Map.entry("clothing_store", "옷 가게"),
          Map.entry("fashion_and_apparel_store", "옷 가게"),
          Map.entry("womens_clothing_store", "여성복 가게"),
          Map.entry("mens_clothing_store", "남성복 가게"),
          Map.entry("childrens_clothing_store", "아동복 가게"),
          Map.entry("second_hand_clothing_store", "빈티지 옷 가게"),
          Map.entry("second_hand_store", "중고품 가게"),
          Map.entry("fashion_boutique", "패션 부티크"),
          Map.entry("fashion_accessories_store", "패션 잡화점"),
          Map.entry("shoe_store", "신발 가게"),
          Map.entry("jewelry_store", "보석 가게"),
          Map.entry("eyewear_store", "안경점"),
          Map.entry("luggage_store", "가방 가게"),
          Map.entry("lingerie_store", "속옷 가게"),
          Map.entry("bridal_shop", "웨딩숍"),
          Map.entry("costume_store", "코스튬 가게"),
          Map.entry("pharmacy", "약국"),
          Map.entry("drugstore", "드러그스토어"),
          Map.entry("cosmetics_and_fragrance_store", "화장품 가게"),
          Map.entry("beauty_supply_store", "미용용품점"),
          Map.entry("hair_supply_store", "미용용품점"),
          Map.entry("bookstore", "서점"),
          Map.entry("music_and_dvd_store", "음반 가게"),
          Map.entry("musical_instrument_store", "악기점"),
          Map.entry("electronics_store", "전자제품 매장"),
          Map.entry("computer_store", "컴퓨터 매장"),
          Map.entry("camera_and_photography_store", "카메라 가게"),
          Map.entry("toy_store", "장난감 가게"),
          Map.entry("hobby_shop", "취미용품점"),
          Map.entry("arts_crafts_and_hobby_store", "공예용품점"),
          Map.entry("sporting_goods_store", "스포츠용품점"),
          Map.entry("outdoor_store", "아웃도어 매장"),
          Map.entry("hunting_and_fishing_store", "낚시용품점"),
          Map.entry("bike_store", "자전거 가게"),
          Map.entry("home_goods_store", "생활용품점"),
          Map.entry("antique_store", "골동품 가게"),
          Map.entry("flowers_and_gifts_store", "선물 가게"),
          Map.entry("gift_shop", "선물 가게"),
          Map.entry("souvenir_store", "기념품 가게"),
          Map.entry("florist", "꽃집"));

  private PlaceKinds() {}

  /** "미술관", "라멘집". 이름에 神社·寺가 있으면 분류보다 이름을 믿는다. 표에 없으면 묶음 이름. */
  static String label(String name, String category, PlaceGroup group) {
    if (group == PlaceGroup.SIGHT && name != null) {
      if (SHRINE.matcher(name).find()) {
        return "신사";
      }
      if (TEMPLE.matcher(name).find()) {
        return "절";
      }
    }
    String label = category == null ? null : LABELS.get(category);
    if (label != null) {
      return label;
    }
    return switch (group) {
      case SIGHT -> "명소";
      case FOOD -> "음식점";
      case SHOPPING -> "가게";
    };
  }

  /**
   * 규칙으로 쓰는 한 줄 이유. 웹 근거에 이름이 나왔으면 그 수를, 아니면 숙소에서의 거리를 쓴다. 입력에 있는 사실만 쓴다.
   *
   * <p>예: "웹 검색 결과 2건에 나온 미술관", "숙소에서 도보 약 5분 거리의 라멘집", "숙소에서 2.4km 거리의 공원".
   */
  static String why(String kind, int evidenceCount, double distanceMeters) {
    if (evidenceCount > 0) {
      return "웹 검색 결과 " + evidenceCount + "건에 나온 " + kind;
    }
    String distance =
        WalkTime.minutes(distanceMeters) <= WALK_TEXT_MAX_MINUTES
            ? WalkTime.walkText(distanceMeters)
            : WalkTime.distanceText(distanceMeters);
    return "숙소에서 " + distance + " 거리의 " + kind;
  }
}
