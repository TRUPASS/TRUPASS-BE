package com.trupass.core.domain.place.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 웹 근거(제목·발췌)에 후보 장소 이름이 나오는지 본다. LLM 없이 문자열로만 대조한다.
 *
 * <p>표기를 맞춘 뒤(NFKC, 소문자, 로마자 성조·악센트 제거, 공백·문장부호 제거) 포함 여부를 본다. 베트남어 이름("Cầu Rồng")을 성조 없이 쓴 글("Cau
 * Rong")과도 맞추기 위해서다. 짧은 이름은 엉뚱한 글에도 들어 있어서(예: "天正") 한자·가나가 섞인 이름은 {@value #MIN_CJK}자, 영문 이름은
 * {@value #MIN_LATIN}자 이상만 쓴다. "공원·역·카페" 같은 일반 명사만으로 된 이름도 쓰지 않는다. 로마자 이름은 낱말이 모두 일반 명사면("Seafood
 * Restaurant", "Nhà Hàng Hải Sản") 쓰지 않는다.
 *
 * <p>한계: Overture 이름은 일본어·영어라 한국어 글("오호리 공원")과는 맞지 않는다. 한국어 이름은 다음 단계(LLM)에서 붙인다.
 */
final class PlaceNameMatcher {
  static final int MIN_CJK = 3;
  static final int MIN_LATIN = 6;
  // 공백, 유니코드 문장부호(\p{P}: — ・ 「」 【】 등), 그리고 문장부호 범주가 아닌 물결표·전각 기호를 지운다.
  private static final Pattern REMOVED = Pattern.compile("[\\s\\p{P}\\p{Punct}～〜｜|]+");
  private static final Pattern CJK =
      Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}]");
  // 로마자 뒤에 붙은 결합 부호(성조·악센트). 가나의 탁점(゛)은 가나 뒤에 붙으므로 지우지 않는다.
  private static final Pattern LATIN_MARKS = Pattern.compile("(\\p{IsLatin})\\p{M}+");
  // 로마자 이름을 낱말로 나눌 때 쓴다.
  private static final Pattern WORD_SEPARATOR = Pattern.compile("[\\s\\p{P}\\p{Punct}～〜｜|]+");

  /** 이름 전체가 이것과 같으면 쓰지 않는다. 표기를 맞춘 값으로 갖고 있다. */
  private static final Set<String> GENERIC =
      Stream.of(
              "公園",
              "駅",
              "カフェ",
              "ラーメン",
              "居酒屋",
              "食堂",
              "寿司",
              "焼肉",
              "喫茶",
              "神社",
              "お寺",
              "美術館",
              "博物館",
              "レストラン",
              "ショッピング",
              "商店街",
              "市場",
              "cafe",
              "restaurant",
              "park",
              "station",
              "shopping",
              "コンビニ",
              "ドラッグストア",
              "スターバックス",
              "starbucks",
              "coffee",
              "coffee shop",
              "seafood",
              "massage",
              "market",
              "night market",
              "homestay",
              "beach bar",
              "nhà hàng",
              "quán ăn",
              "cà phê",
              "hải sản",
              "chợ đêm",
              "bãi biển",
              "khách sạn")
          .map(PlaceNameMatcher::normalize)
          .collect(Collectors.toUnmodifiableSet());

  /** 로마자 이름에서 이 낱말만으로 된 이름은 쓰지 않는다(영어와 성조를 뗀 베트남어). 고유한 낱말이 하나라도 있으면("Chợ Hàn"의 "han") 쓴다. */
  private static final Set<String> GENERIC_WORDS =
      Set.of(
          // 영어
          "the",
          "and",
          "of",
          "cafe",
          "coffee",
          "shop",
          "store",
          "restaurant",
          "bistro",
          "kitchen",
          "grill",
          "bbq",
          "bar",
          "pub",
          "beer",
          "food",
          "seafood",
          "street",
          "local",
          "best",
          "market",
          "night",
          "mall",
          "center",
          "centre",
          "plaza",
          "park",
          "beach",
          "station",
          "shopping",
          "massage",
          "spa",
          "salon",
          "hotel",
          "hostel",
          "resort",
          "homestay",
          "villa",
          "apartment",
          "house",
          "bakery",
          "museum",
          "temple",
          "pagoda",
          "noodle",
          "noodles",
          // 베트남어(성조를 뗀 형태)
          "nha",
          "hang",
          "quan",
          "an",
          "ca",
          "phe",
          "cho",
          "dem",
          "bai",
          "bien",
          "khach",
          "san",
          "hai",
          "tiem",
          "banh",
          "mi",
          "pho",
          "bun",
          "com",
          "lau",
          "nuong",
          "oc",
          "che",
          "chua");

  private PlaceNameMatcher() {}

  /** 표기 맞추기: NFKC → 소문자 → 로마자 성조·악센트 제거 → 공백·문장부호 제거. */
  static String normalize(String text) {
    return REMOVED.matcher(fold(text)).replaceAll("");
  }

  /**
   * NFKC → 소문자 → 로마자 뒤의 결합 부호 제거(ầ → a, ơ → o, é → e) → đ → d. 한자·가나·한글은 그대로 둔다(NFD로 나눈 뒤 NFC로 다시
   * 붙인다).
   */
  private static String fold(String text) {
    if (text == null) {
      return "";
    }
    String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    String nfd = Normalizer.normalize(nfkc, Normalizer.Form.NFD);
    String stripped = LATIN_MARKS.matcher(nfd).replaceAll("$1");
    return Normalizer.normalize(stripped, Normalizer.Form.NFC).replace('đ', 'd');
  }

  /**
   * 이 장소를 찾을 때 쓸 이름들(표기를 맞춘 값). 쓸 수 있는 이름이 없으면 빈 목록.
   *
   * <p>"一蘭 天神西通り店"처럼 끝 낱말이 지점명(…店)이면 지점명을 뗀 이름도 넣는다.
   */
  static List<String> keys(String name, String nameAlt) {
    Set<String> keys = new LinkedHashSet<>();
    addKey(keys, name);
    if (name != null) {
      String[] words = name.strip().split("[\\s　]+");
      if (words.length > 1 && words[words.length - 1].endsWith("店")) {
        addKey(keys, String.join("", java.util.Arrays.copyOf(words, words.length - 1)));
      }
    }
    addKey(keys, nameAlt);
    return new ArrayList<>(keys);
  }

  private static void addKey(Set<String> keys, String raw) {
    String key = normalize(raw);
    if (key.isEmpty() || GENERIC.contains(key)) {
      return;
    }
    boolean cjk = CJK.matcher(key).find();
    if (!cjk && onlyGenericWords(raw)) {
      return;
    }
    if (key.codePointCount(0, key.length()) >= (cjk ? MIN_CJK : MIN_LATIN)) {
      keys.add(key);
    }
  }

  /** 로마자 이름의 낱말이 모두 일반 명사인지. */
  private static boolean onlyGenericWords(String raw) {
    for (String word : WORD_SEPARATOR.split(fold(raw))) {
      if (!word.isEmpty() && !GENERIC_WORDS.contains(word)) {
        return false;
      }
    }
    return true;
  }

  /**
   * 서로 다른 장소(300m보다 떨어진 곳)가 함께 쓰는 이름. 체인점 이름("スターバックス コーヒー 上野恩賜公園店"과 "… アトレ上野店"의 지점명을 뗀 이름, 지점명 없는
   * "ドトールコーヒーショップ" 여러 곳)이 여기에 든다. 이런 이름만 나온 글은 어느 지점을 말하는지 알 수 없어서 대조에 쓰지 않는다. 300m 안의 같은 이름은 출처마다
   * 따로 들어온 같은 장소라 그대로 쓴다.
   */
  static Set<String> ambiguousKeys(List<PlaceCandidate> candidates) {
    Map<String, List<PlaceCandidate>> byKey = new HashMap<>();
    for (PlaceCandidate candidate : candidates) {
      for (String key : keys(candidate.name(), candidate.nameAlt())) {
        byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(candidate);
      }
    }
    Set<String> ambiguous = new HashSet<>();
    byKey.forEach((key, places) -> {
      for (int i = 0; i < places.size() && !ambiguous.contains(key); i++) {
        for (int j = i + 1; j < places.size(); j++) {
          if (PlaceRanker.meters(places.get(i), places.get(j)) > PlaceRanker.DUPLICATE_METERS) {
            ambiguous.add(key);
            break;
          }
        }
      }
    });
    return ambiguous;
  }

  /** 표기를 맞춘 글({@link #normalize})에 이름 중 하나가 들어 있으면 true. */
  static boolean mentioned(List<String> keys, String normalizedText) {
    for (String key : keys) {
      if (normalizedText.contains(key)) {
        return true;
      }
    }
    return false;
  }
}
