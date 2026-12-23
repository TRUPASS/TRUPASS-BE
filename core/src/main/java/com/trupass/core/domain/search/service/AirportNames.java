package com.trupass.core.domain.search.service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 공항 코드(IATA) → 화면에 쓰는 한국어 공항 이름. 요청 표의 "구간" 줄(예: "인천, 김포 → 오사카 (간사이, 이타미)")에 쓴다.
 *
 * <p>지원 도시({@link CityCatalog})의 공항만 둔다. 도시를 늘리면 여기도 같이 늘린다.
 */
public final class AirportNames {
  private static final Map<String, String> NAMES =
      Map.ofEntries(
          Map.entry("ICN", "인천"),
          Map.entry("GMP", "김포"),
          Map.entry("PUS", "김해"),
          Map.entry("CJU", "제주"),
          Map.entry("KIX", "간사이"),
          Map.entry("ITM", "이타미"),
          Map.entry("UKB", "고베"),
          Map.entry("NRT", "나리타"),
          Map.entry("HND", "하네다"),
          Map.entry("FUK", "후쿠오카"),
          Map.entry("CTS", "신치토세"),
          Map.entry("NGO", "주부"),
          Map.entry("BKK", "수완나품"),
          Map.entry("DMK", "돈므앙"),
          Map.entry("TPE", "타오위안"),
          Map.entry("TSA", "쑹산"),
          Map.entry("HKG", "홍콩"),
          Map.entry("SIN", "창이"),
          Map.entry("DAD", "다낭"));

  /** 도시 코드(Duffel에 넘기는 값) → 그 도시에서 함께 찾는 공항. 순서는 화면에 보여 줄 순서. */
  private static final Map<String, List<String>> CITY_AIRPORTS =
      Map.ofEntries(
          Map.entry("SEL", List.of("ICN", "GMP")),
          Map.entry("PUS", List.of("PUS")),
          Map.entry("CJU", List.of("CJU")),
          Map.entry("OSA", List.of("KIX", "ITM")),
          Map.entry("TYO", List.of("NRT", "HND")),
          Map.entry("FUK", List.of("FUK")),
          Map.entry("SPK", List.of("CTS")),
          Map.entry("NGO", List.of("NGO")),
          Map.entry("BKK", List.of("BKK", "DMK")),
          Map.entry("TPE", List.of("TPE", "TSA")),
          Map.entry("HKG", List.of("HKG")),
          Map.entry("SIN", List.of("SIN")),
          Map.entry("DAD", List.of("DAD")));

  private AirportNames() {}

  static Set<String> codes() {
    return NAMES.keySet();
  }

  /** 공항의 한국어 이름(예: ICN → 인천). 모르는 공항이면 null. */
  public static @Nullable String nameOf(String airportCode) {
    return NAMES.get(airportCode);
  }

  /** 그 도시에서 함께 찾는 공항의 한국어 이름(예: SEL → 인천, 김포). 모르는 도시면 빈 목록. */
  public static List<String> namesOfCity(String cityCode) {
    return CITY_AIRPORTS.getOrDefault(cityCode, List.of()).stream().map(NAMES::get).toList();
  }
}
