package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.SearchCondition;
import com.trupass.core.domain.search.entity.enums.ConditionCategory;
import com.trupass.core.domain.search.service.CityCatalog.City;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * 확정한 검색 조건({@link SearchCriteria})을 결과 화면 요청 표("이렇게 찾았습니다")의 한 줄씩으로 바꾼다.
 *
 * <p>값은 화면에 그대로 보여 줄 한국어다. BE가 채워 넣었거나 바꾼 조건은 {@code note}에 그 이유(resolver의 assumptions)를 붙인다. 첫
 * 검색이라 {@code changed}는 모두 false다.
 */
final class SearchConditionBuilder {
  static final String NO_LIMIT = "제한 없음";

  /** 출발일 줄의 이름. 항공을 앞뒤 날짜로 넓혀 찾았으면 {@link #widen}이 이 줄을 고친다. */
  static final String DEPARTURE_LABEL = "가는 날";

  static final String EXPERIENCE_NOTE = "체험 검색은 아직 하지 않습니다. 추천 이유에만 반영합니다.";
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy.MM.dd");

  private SearchConditionBuilder() {}

  static List<SearchCondition> build(Long versionId, SearchCriteria criteria) {
    List<String> assumptions = criteria.assumptions();
    List<Line> lines = new ArrayList<>();

    lines.add(
        new Line(
            ConditionCategory.FLIGHT, "출발지", city(criteria.origin()), note(assumptions, "출발지")));
    lines.add(
        new Line(
            ConditionCategory.FLIGHT,
            "도착지",
            city(criteria.destination()),
            note(assumptions, "추가 도시")));
    lines.add(
        new Line(ConditionCategory.FLIGHT, DEPARTURE_LABEL, date(criteria.departureDate()), null));
    lines.add(
        new Line(
            ConditionCategory.FLIGHT,
            "오는 날",
            date(criteria.returnDate()),
            note(assumptions, "돌아오는 날")));
    lines.add(
        new Line(
            ConditionCategory.FLIGHT,
            "출발 시간대",
            period(criteria),
            note(assumptions, "시간대", "교통수단")));
    lines.add(
        new Line(
            ConditionCategory.FLIGHT,
            "인원",
            "성인 " + criteria.adults() + "명",
            note(assumptions, "인원")));
    lines.add(
        new Line(
            ConditionCategory.FLIGHT,
            "예산",
            criteria.budgetKrw() == null ? NO_LIMIT : won(criteria.budgetKrw()),
            null));

    lines.add(new Line(ConditionCategory.STAY, "숙박", criteria.nights() + "박", null));
    lines.add(
        new Line(
            ConditionCategory.STAY,
            "리뷰 점수",
            criteria.minReviewScore() == null
                ? NO_LIMIT
                : BigDecimal.valueOf(criteria.minReviewScore()).stripTrailingZeros().toPlainString()
                    + "점 이상(10점 만점)",
            note(assumptions, "리뷰 점수")));
    if (!criteria.accommodationPreferences().isEmpty()) {
      lines.add(
          new Line(
              ConditionCategory.STAY,
              "숙소 선호",
              String.join(", ", criteria.accommodationPreferences()),
              "추천 이유에 반영합니다."));
    }

    String purpose = firstNonBlank(criteria.purpose(), criteria.coreTravelGoal());
    if (purpose != null) {
      lines.add(new Line(ConditionCategory.EXPERIENCE, "여행 목적", purpose, EXPERIENCE_NOTE));
    }

    List<SearchCondition> conditions = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      Line line = lines.get(i);
      conditions.add(
          new SearchCondition(
              versionId,
              line.category(),
              line.label(),
              truncate(line.value(), 200),
              truncate(line.note(), 500),
              false,
              i + 1));
    }
    return List.copyOf(conditions);
  }

  private record Line(ConditionCategory category, String label, String value, String note) {}

  /**
   * 항공을 요청일 앞뒤 {@code days}일까지 넓혀 찾았다고 출발일 줄에 표시한다. 예: "2026.12.20 (일) (앞뒤 1일)".
   *
   * <p>출발일 줄({@link #DEPARTURE_LABEL})이 없으면 아무것도 하지 않는다.
   */
  static void widen(List<SearchCondition> conditions, int days) {
    for (SearchCondition condition : conditions) {
      if (!DEPARTURE_LABEL.equals(condition.getLabel())) {
        continue;
      }
      String reason = "요청한 날짜에 맞는 항공편이 적어 앞뒤 " + days + "일로 넓혀 찾았습니다.";
      String note = condition.getNote() == null ? reason : condition.getNote() + " " + reason;
      condition.update(
          truncate(condition.getValue() + " (앞뒤 " + days + "일)", 200), truncate(note, 500));
      return;
    }
  }

  private static String city(City city) {
    return city.nameKo() + "(" + city.code() + ")";
  }

  static String date(LocalDate date) {
    return date.format(DATE)
        + " ("
        + date.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN)
        + ")";
  }

  private static String period(SearchCriteria criteria) {
    if (criteria.departureTimeFrom() == null) {
      return NO_LIMIT;
    }
    String name =
        switch (criteria.departurePeriod()) {
          case "morning" -> "오전";
          case "afternoon" -> "오후";
          case "evening" -> "저녁";
          default -> "시간대";
        };
    return name + " " + criteria.departureTimeFrom() + "–" + criteria.departureTimeTo();
  }

  private static String won(long amount) {
    return String.format(Locale.KOREA, "%,d원", amount);
  }

  /** resolver가 남긴 안내 중 이 조건에 해당하는 것만 이어 붙인다. 없으면 null. */
  private static String note(List<String> assumptions, String... keywords) {
    String joined =
        assumptions.stream()
            .filter(a -> {
              for (String keyword : keywords) {
                if (a.contains(keyword)) {
                  return true;
                }
              }
              return false;
            })
            .collect(Collectors.joining(" "));
    return joined.isBlank() ? null : joined;
  }

  private static String firstNonBlank(String a, String b) {
    if (a != null && !a.isBlank()) {
      return a;
    }
    if (b != null && !b.isBlank()) {
      return b;
    }
    return null;
  }

  private static String truncate(String value, int max) {
    if (value == null || value.length() <= max) {
      return value;
    }
    return value.substring(0, max - 1) + "…";
  }
}
