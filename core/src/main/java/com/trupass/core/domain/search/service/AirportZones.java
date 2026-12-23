package com.trupass.core.domain.search.service;

import java.time.ZoneId;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 공항 코드(IATA) → 시간대. 공급사는 항공 시각을 공항 현지 시각으로만 준다. {@link AirportNames}에 공항을 늘리면 여기도 같이 늘린다. */
public final class AirportZones {
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final ZoneId BANGKOK = ZoneId.of("Asia/Bangkok");
  private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");

  private static final Map<String, ZoneId> ZONES =
      Map.ofEntries(
          Map.entry("ICN", SEOUL),
          Map.entry("GMP", SEOUL),
          Map.entry("PUS", SEOUL),
          Map.entry("CJU", SEOUL),
          Map.entry("KIX", TOKYO),
          Map.entry("ITM", TOKYO),
          Map.entry("UKB", TOKYO),
          Map.entry("NRT", TOKYO),
          Map.entry("HND", TOKYO),
          Map.entry("FUK", TOKYO),
          Map.entry("CTS", TOKYO),
          Map.entry("NGO", TOKYO),
          Map.entry("BKK", BANGKOK),
          Map.entry("DMK", BANGKOK),
          Map.entry("TPE", TAIPEI),
          Map.entry("TSA", TAIPEI),
          Map.entry("HKG", ZoneId.of("Asia/Hong_Kong")),
          Map.entry("SIN", ZoneId.of("Asia/Singapore")),
          Map.entry("DAD", ZoneId.of("Asia/Ho_Chi_Minh")));

  private AirportZones() {}

  /** 공항의 시간대. 모르는 공항이면 null. */
  public static @Nullable ZoneId of(String airportCode) {
    return ZONES.get(airportCode);
  }
}
