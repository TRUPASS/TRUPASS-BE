package com.trupass.core.domain.search.service;

import java.util.Map;

/**
 * 공항 코드(IATA) → 화면에 쓰는 한국어 공항 이름. 결과 화면의 "인천 ICN → 나리타 NRT" 같은 줄에 쓴다.
 *
 * <p>지원 도시({@link CityCatalog})의 공항만 둔다. 도시를 늘리면 여기도 같이 늘린다. 없는 코드는 null이라 화면이 코드를 그대로 보여 준다.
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

  private AirportNames() {}

  /** 모르는 코드나 null이면 null. */
  public static String name(String iataCode) {
    return iataCode == null ? null : NAMES.get(iataCode);
  }
}
