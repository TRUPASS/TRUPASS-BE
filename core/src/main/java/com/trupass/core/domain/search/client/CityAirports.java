package com.trupass.core.domain.search.client;

import java.util.List;
import java.util.Map;

/**
 * IATA 도시 코드의 공항 목록. 도시 코드를 받지 않고 공항 코드만 받는 공급사(마이리얼트립 MCP)가 쓴다. Kiwi.com은 도시 코드를 그대로 받아서 쓰지 않는다.
 * Ignav는 도시 코드로 물으면 일부 공항 사이 항공권만 주어서 처음부터 대표 공항(primary)으로 묻는다. 앞에 있는 공항이 국제선 대표 공항이다. 목록은 {@code
 * CityCatalog}의 도시와 맞춘다.
 */
public final class CityAirports {

  private static final Map<String, List<String>> AIRPORTS =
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

  private CityAirports() {}

  /** 대표 공항 코드. 목록에 없는 코드는 이미 공항 코드라고 보고 그대로 돌려준다. */
  public static String primary(String cityOrAirportCode) {
    return all(cityOrAirportCode).get(0);
  }

  /** 도시의 공항 코드 전부. 목록에 없는 코드면 그 코드 하나다. */
  public static List<String> all(String cityOrAirportCode) {
    return AIRPORTS.getOrDefault(cityOrAirportCode, List.of(cityOrAirportCode));
  }
}
