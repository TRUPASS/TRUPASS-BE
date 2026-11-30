package com.trupass.core.domain.place.service;

import java.text.Normalizer;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 숙소 주변 동네 이름(예: 上野, 天神, 難波)을 장소 주소에서 뽑는다. 도시 전체("東京 観光")로 찾으면 숙소 근처 가게가 글에 잘 나오지 않아서, 웹 검색어에 동네
 * 이름을 넣는다.
 *
 * <p>일본 주소는 "東京都台東区上野6丁目3-14"처럼 도도부현 → 시 → 구 → 동네 → 번지 순이다. 앞의 행정 단위를 떼고 숫자·丁目 앞까지를 동네 이름으로 본다. 영문
 * 주소("1 Chome-12-13 Higashiueno")는 쓰지 않는다.
 */
final class PlaceAreaNames {
  /** 가장 가까운 장소 몇 곳의 주소로 정할지 */
  static final int NEAREST = 40;

  /** 동네 이름이 이만큼은 나와야 그 동네로 본다 */
  static final int MIN_COUNT = 3;

  // 都·道·府는 이름이 정해져 있다. 県 앞에는 区·市가 오지 않는다("渋谷区道玄坂"의 道를 도도부현으로 보지 않게).
  private static final Pattern PREFECTURE =
      Pattern.compile("^(?:東京都|北海道|大阪府|京都府|[^0-9\\s区市]{2,3}?県)");
  // 시 이름 앞에 区가 끼지 않는다("新宿区市谷田町"의 市를 시로 보지 않게).
  private static final Pattern CITY = Pattern.compile("^[^0-9\\s区]{2,4}?市(?=.)");
  private static final Pattern WARD = Pattern.compile("^[^0-9\\s]{1,4}?区(?=.)");
  // 숫자·丁目·한자 숫자 丁目(上野三丁目) 앞까지가 동네 이름이다.
  private static final Pattern TOWN =
      Pattern.compile(
          "^([\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー々ヶ]+?)"
              + "(?:[0-9]|[一二三四五六七八九十]+丁目|丁目|\\s|,|$)");
  private static final Pattern STARTS_CJK =
      Pattern.compile("^[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}]");

  private PlaceAreaNames() {}

  /** 주소 하나의 동네 이름. 못 뽑으면 빈 값. */
  static Optional<String> townOf(String address) {
    if (address == null || address.isBlank()) {
      return Optional.empty();
    }
    String text = Normalizer.normalize(address, Normalizer.Form.NFKC).strip();
    if (!STARTS_CJK.matcher(text).find()) {
      return Optional.empty();
    }
    text = PREFECTURE.matcher(text).replaceFirst("");
    text = CITY.matcher(text).replaceFirst("");
    text = WARD.matcher(text).replaceFirst("");
    Matcher town = TOWN.matcher(text);
    if (!town.find()) {
      return Optional.empty();
    }
    String name = town.group(1);
    return name.length() >= 2 ? Optional.of(name) : Optional.empty();
  }

  /** 숙소에서 가까운 장소들의 주소로 가장 많이 나오는 동네 이름. */
  static Optional<String> nearestArea(Collection<PlaceCandidate> candidates) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    candidates.stream()
        .sorted(Comparator.comparingDouble(PlaceCandidate::distanceMeters))
        .limit(NEAREST)
        .map(c -> townOf(c.address()))
        .flatMap(Optional::stream)
        .forEach(town -> counts.merge(town, 1, Integer::sum));
    return counts.entrySet().stream()
        .filter(e -> e.getValue() >= MIN_COUNT)
        .max(Map.Entry.comparingByValue())
        .map(Map.Entry::getKey);
  }
}
