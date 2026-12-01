package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.TravelInfoClientResDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 외교부 여행경보 · 입국허가요건 줄을 목적지 표식으로 바꾸는 규칙.
 *
 * <ul>
 *   <li>여행경보는 나라 안에서 가장 높은 단계와 "나머지 지역"의 단계를 함께 보여 준다.
 *   <li>무비자는 일반여권 칸의 "90일" · "3개월" · "X"만 읽고, 모르는 문구는 표식을 만들지 않는다.
 *   <li>공공데이터가 늦게 고쳐진 나라는 {@link #CORRECTIONS}로 바로잡는다.
 *   <li>조회 표에는 도시 목록에 있는 해외 나라({@link #COUNTRIES})만 담는다.
 * </ul>
 */
final class DestinationBadgeRules {
  private static final Logger log = LoggerFactory.getLogger(DestinationBadgeRules.class);

  /** 나라의 여행경보 요약. {@code level}은 가장 높은 단계다. */
  record Advisory(int level, String label, SearchResDTO.AdvisoryTone tone) {}

  /** 일반여권 무비자. {@code freeDays}가 null이면 비자가 필요하다. */
  record Visa(Integer freeDays, String label) {}

  /** 조회 표에 담는 나라. 외교부 줄은 숫자 코드, 그다음 한국어 이름으로 맞춘다. */
  record Country(String code, String isoNumeric, List<String> names) {}

  /** 공공데이터가 아직 반영하지 않은 무비자 일수 변경. */
  record VisaCorrection(
      String countryCode,
      int fromDays,
      int toDays,
      LocalDate effective,
      LocalDate checked,
      String source) {}

  static final List<Country> COUNTRIES =
      List.of(
          new Country("JP", "392", List.of("일본")),
          new Country("TH", "764", List.of("태국")),
          new Country("TW", "158", List.of("대만", "타이완")),
          new Country("HK", "344", List.of("홍콩")),
          new Country("SG", "702", List.of("싱가포르")),
          new Country("VN", "704", List.of("베트남")));

  static final List<VisaCorrection> CORRECTIONS =
      List.of(
          new VisaCorrection(
              "VN",
              15,
              45,
              LocalDate.of(2023, 8, 15),
              LocalDate.of(2026, 11, 25),
              "베트남 정부 결의 127/NQ-CP, 2023-08-15 시행"));

  static final String[] LEVEL_LABELS = {"", "여행유의", "여행자제", "출국권고", "여행금지"};

  static final Pattern REST_OF_COUNTRY =
      Pattern.compile("제외한\\s*(전\\s*)?지역|외\\s*전\\s*지역|그\\s*외\\s*지역|나머지\\s*지역");

  private static final Pattern VISA_REQUIRED = Pattern.compile("^[Xx×]");
  private static final Pattern DAYS = Pattern.compile("^(\\d{1,3})\\s*일");
  private static final Pattern MONTHS = Pattern.compile("^(\\d{1,2})\\s*개월");
  private static final Pattern NUMERIC = Pattern.compile("\\d{1,4}");
  private static final Pattern TRAILING_PAREN = Pattern.compile("\\([^()]*\\)$");
  private static final Pattern WHITESPACE = Pattern.compile("\\s+");

  private DestinationBadgeRules() {}

  /**
   * 한 나라의 경보 줄을 요약한다. 1~4단계 줄이 없으면 비어 있다.
   *
   * <p>"나머지 지역" 줄이 있으면 그중 가장 낮은 단계, 없으면 "전체" 줄 중 가장 높은 단계를 나라 전체의 단계로 본다.
   */
  static Optional<Advisory> advisory(List<TravelInfoClientResDTO.AdvisoryRow> rowsOfOneCountry) {
    List<TravelInfoClientResDTO.AdvisoryRow> rows =
        rowsOfOneCountry.stream().filter(row -> row.level() >= 1 && row.level() <= 4).toList();
    if (rows.isEmpty()) {
      return Optional.empty();
    }
    int max = rows.stream().mapToInt(TravelInfoClientResDTO.AdvisoryRow::level).max().orElse(0);
    int base =
        rows.stream()
            .filter(row -> REST_OF_COUNTRY.matcher(nfkc(row.remark())).find())
            .mapToInt(TravelInfoClientResDTO.AdvisoryRow::level)
            .min()
            .orElseGet(() ->
                rows.stream()
                    .filter(row -> "전체".equals(nfkc(row.regionType()).strip()))
                    .mapToInt(TravelInfoClientResDTO.AdvisoryRow::level)
                    .max()
                    .orElse(0));
    String label;
    if (base == max) {
      label = "여행경보 " + max + "단계 " + LEVEL_LABELS[max];
    } else if (base > 0) {
      label = "여행경보 " + base + "단계 " + LEVEL_LABELS[base] + " · 일부 지역 " + max + "단계";
    } else {
      label = "여행경보 일부 지역 " + max + "단계 " + LEVEL_LABELS[max];
    }
    int tone = Math.max(base, 1);
    SearchResDTO.AdvisoryTone advisoryTone;
    if (max == 4 || tone >= 3) {
      advisoryTone = SearchResDTO.AdvisoryTone.DANGER;
    } else if (tone == 2) {
      advisoryTone = SearchResDTO.AdvisoryTone.CAUTION;
    } else {
      advisoryTone = SearchResDTO.AdvisoryTone.INFO;
    }
    return Optional.of(new Advisory(max, label, advisoryTone));
  }

  /** 일반여권 무비자 칸을 읽는다. 모르는 문구는 비어 있다(공개 자료라 문구를 INFO로 남긴다). */
  static Optional<Visa> visa(String countryCode, String generalPassportText) {
    String text = nfkc(generalPassportText).strip();
    if (text.isEmpty()) {
      return Optional.empty();
    }
    Integer days;
    String label;
    Matcher days1 = DAYS.matcher(text);
    Matcher months = MONTHS.matcher(text);
    if (VISA_REQUIRED.matcher(text).find()) {
      days = null;
      label = "비자 필요";
    } else if (days1.find() && inRange(days1.group(1), 1, 365)) {
      days = Integer.parseInt(days1.group(1));
      label = "무비자 " + days + "일";
    } else if (months.find() && inRange(months.group(1), 1, 12)) {
      int count = Integer.parseInt(months.group(1));
      days = count * 30;
      label = "무비자 " + count + "개월";
    } else {
      log.info("mofa visa text not understood: country={} text={}", countryCode, text);
      return Optional.empty();
    }
    String suffix = "";
    if (text.contains("ESTA")) {
      suffix = " · ESTA 필요";
    } else if (text.contains("eTA") || text.contains("전자여행허가")) {
      suffix = " · 전자여행허가 필요";
    }
    for (VisaCorrection correction : CORRECTIONS) {
      if (correction.countryCode().equals(countryCode)
          && days != null
          && days == correction.fromDays()) {
        days = correction.toDays();
        label = "무비자 " + correction.toDays() + "일";
      }
    }
    return Optional.of(new Visa(days, label + suffix));
  }

  /**
   * 외교부 줄의 나라를 조회 표의 코드로 맞춘다. 숫자 코드를 먼저 보고, 다음에 한국어 이름을 본다. 알파벳 코드는 틀린 줄이 있어(가나가 "GA") 이름이 비었을 때만
   * 쓴다. 조회 표에 없는 나라는 비어 있다.
   */
  static Optional<String> resolveCountry(String isoNumeric, String name, String alpha2) {
    String numeric = isoNumeric == null ? "" : isoNumeric.strip();
    if (NUMERIC.matcher(numeric).matches()) {
      int value = Integer.parseInt(numeric);
      for (Country country : COUNTRIES) {
        if (Integer.parseInt(country.isoNumeric()) == value) {
          return Optional.of(country.code());
        }
      }
    }
    String key = nameKey(name);
    if (!key.isEmpty()) {
      for (Country country : COUNTRIES) {
        if (country.names().stream().anyMatch(candidate -> nameKey(candidate).equals(key))) {
          return Optional.of(country.code());
        }
      }
      return Optional.empty();
    }
    String code = alpha2 == null ? "" : alpha2.strip().toUpperCase(Locale.ROOT);
    return COUNTRIES.stream().map(Country::code).filter(code::equals).findFirst();
  }

  /** 조회 표에 있는 나라인지. */
  static boolean inCatalog(String countryCode) {
    return COUNTRIES.stream().anyMatch(country -> country.code().equals(countryCode));
  }

  /** 경보 목록을 조회 표 나라별 요약으로 바꾼다. 조회 표에 없는 나라와 경보가 없는 나라는 뺀다. */
  static Map<String, Advisory> advisoryTable(List<TravelInfoClientResDTO.AdvisoryRow> rows) {
    Map<String, List<TravelInfoClientResDTO.AdvisoryRow>> byCountry = new LinkedHashMap<>();
    for (TravelInfoClientResDTO.AdvisoryRow row : rows) {
      resolveCountry("", row.countryName(), row.countryCode())
          .ifPresent(code -> byCountry.computeIfAbsent(code, k -> new ArrayList<>()).add(row));
    }
    Map<String, Advisory> table = new LinkedHashMap<>();
    byCountry.forEach(
        (code, countryRows) -> advisory(countryRows).ifPresent(a -> table.put(code, a)));
    return table;
  }

  /** 입국허가요건 목록을 조회 표 나라별 무비자로 바꾼다. 조회 표에 없는 나라와 읽지 못한 문구는 뺀다. */
  static Map<String, Visa> visaTable(List<TravelInfoClientResDTO.VisaRow> rows) {
    Map<String, Visa> table = new LinkedHashMap<>();
    for (TravelInfoClientResDTO.VisaRow row : rows) {
      resolveCountry(row.isoNumeric(), row.countryName(), row.countryCode())
          .filter(code -> !table.containsKey(code))
          .ifPresent(
              code -> visa(code, row.generalPassportText()).ifPresent(v -> table.put(code, v)));
    }
    return table;
  }

  private static boolean inRange(String digits, int min, int max) {
    int value = Integer.parseInt(digits);
    return value >= min && value <= max;
  }

  private static String nameKey(String name) {
    String key = WHITESPACE.matcher(nfkc(name)).replaceAll("");
    return TRAILING_PAREN.matcher(key).replaceAll("");
  }

  private static String nfkc(String text) {
    return text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC);
  }
}
