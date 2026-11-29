package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.SearchCondition;
import com.trupass.core.domain.search.entity.enums.ConditionCategory;
import com.trupass.core.domain.search.service.CityCatalog.City;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 확정한 검색 조건({@link SearchCriteria})을 결과 화면 요청 표("이렇게 찾았습니다")의 한 줄씩으로 바꾼다. 줄 이름과 값 모양은 FE 와이어프레임을
 * 따른다.
 *
 * <ul>
 *   <li>항공: 구간 · 출발 · 인원
 *   <li>숙소: 기간 · 예산 · 리뷰(정했을 때만) · 숙소 선호(있을 때만)
 *   <li>체험: 여행 목적(있을 때만)
 * </ul>
 *
 * <p>값은 화면에 그대로 보여 줄 한국어다. {@code note}는 값 옆에 붙는 짧은 표식(예: "가까운 공항 포함", "앞뒤 3일로 넓힘")이다. 긴 이유는 버전의
 * 안내(notices)에 따로 있다. 첫 검색이라 {@code changed}는 모두 false다.
 */
final class SearchConditionBuilder {
  static final String NO_LIMIT = "제한 없음";

  /** 출발 줄의 이름. 항공을 앞뒤 날짜로 넓혀 찾았으면 {@link #widen}이 이 줄을 고친다. */
  static final String DEPARTURE_LABEL = "출발";

  static final String MARK_NEARBY_AIRPORTS = "가까운 공항 포함";
  static final String MARK_ORIGIN_GUESSED = "출발지 추정";
  static final String MARK_CITIES_SKIPPED = "추가 도시 제외";
  static final String MARK_DEFAULT = "기본값";
  static final String MARK_RECOMMEND_ONLY = "추천에만 반영";

  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM.dd");

  private SearchConditionBuilder() {}

  static List<SearchCondition> build(Long versionId, SearchCriteria criteria) {
    List<String> assumptions = criteria.assumptions();
    List<Line> lines = new ArrayList<>();

    lines.add(
        new Line(
            ConditionCategory.FLIGHT,
            "구간",
            route(criteria.origin(), criteria.destination()),
            routeMark(criteria, assumptions)));
    lines.add(
        new Line(
            ConditionCategory.FLIGHT,
            DEPARTURE_LABEL,
            departure(criteria, criteria.departureDate(), criteria.departureDate()),
            null));
    lines.add(
        new Line(
            ConditionCategory.FLIGHT,
            "인원",
            "성인 " + criteria.adults() + "명",
            mentions(assumptions, "인원") ? MARK_DEFAULT : null));

    lines.add(
        new Line(
            ConditionCategory.STAY,
            "기간",
            date(criteria.departureDate())
                + " ~ "
                + date(criteria.returnDate())
                + ", "
                + criteria.nights()
                + "박 "
                + (criteria.nights() + 1)
                + "일",
            mentions(assumptions, "돌아오는 날") ? MARK_DEFAULT : null));
    lines.add(
        new Line(
            ConditionCategory.STAY,
            "예산",
            criteria.budgetKrw() == null
                ? NO_LIMIT
                : "항공 + 숙소 " + won(criteria.budgetKrw()) + " 이하",
            null));
    if (criteria.minReviewScore() != null) {
      lines.add(
          new Line(
              ConditionCategory.STAY,
              "리뷰",
              BigDecimal.valueOf(criteria.minReviewScore()).stripTrailingZeros().toPlainString()
                  + "점 이상 (10점 만점)",
              null));
    }
    if (!criteria.accommodationPreferences().isEmpty()) {
      lines.add(
          new Line(
              ConditionCategory.STAY,
              "숙소 선호",
              String.join(", ", criteria.accommodationPreferences()),
              MARK_RECOMMEND_ONLY));
    }

    String purpose = firstNonBlank(criteria.purpose(), criteria.coreTravelGoal());
    if (purpose != null) {
      lines.add(new Line(ConditionCategory.EXPERIENCE, "여행 목적", purpose, MARK_RECOMMEND_ONLY));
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
   * 항공을 요청일 앞뒤 {@code days}일까지 넓혀 찾았다고 출발 줄에 표시한다. 값은 넓힌 날짜 범위로 바꾸고(예: "12.17 (목) ~ 12.23 (수), 오전
   * 06:00 ~ 12:00") 표식은 "앞뒤 N일로 넓힘"이 된다.
   *
   * <p>출발 줄({@link #DEPARTURE_LABEL})이 없으면 아무것도 하지 않는다.
   */
  static void widen(List<SearchCondition> conditions, SearchCriteria criteria, int days) {
    for (SearchCondition condition : conditions) {
      if (!DEPARTURE_LABEL.equals(condition.getLabel())) {
        continue;
      }
      LocalDate requested = criteria.departureDate();
      condition.update(
          truncate(departure(criteria, requested.minusDays(days), requested.plusDays(days)), 200),
          "앞뒤 " + days + "일로 넓힘");
      return;
    }
  }

  /**
   * 수정 요청으로 다시 찾은 버전의 요청 표를 앞 버전과 비교한다. 값이 바뀌었거나 새로 생긴 줄에 {@code changed}를 켜고, 바뀐 내용을 한 줄로 돌려준다(예:
   * "바꾼 조건: 출발 12.20 (일) → 12.21 (월) · 예산 제한 없음 → 항공 + 숙소 1,000,000원 이하"). 줄은 구분과 이름으로 맞춘다. 바뀐 게
   * 없으면 null.
   */
  static String markChanges(List<SearchCondition> previous, List<SearchCondition> current) {
    Map<String, String> before = new LinkedHashMap<>();
    for (SearchCondition condition : previous) {
      before.putIfAbsent(key(condition), condition.getValue());
    }
    List<String> changes = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (SearchCondition condition : current) {
      String key = key(condition);
      seen.add(key);
      String old = before.get(key);
      if (Objects.equals(old, condition.getValue())) {
        continue;
      }
      condition.markChanged();
      changes.add(
          condition.getLabel() + " " + (old == null ? "없음" : old) + " → " + condition.getValue());
    }
    for (SearchCondition condition : previous) {
      if (!seen.contains(key(condition))) {
        changes.add(condition.getLabel() + " " + condition.getValue() + " → 없음");
        seen.add(key(condition));
      }
    }
    return changes.isEmpty() ? null : "바꾼 조건: " + String.join(" · ", changes);
  }

  private static String key(SearchCondition condition) {
    return condition.getCategory() + "/" + condition.getLabel();
  }

  /**
   * "인천, 김포 → 오사카 (간사이, 이타미)". 출발은 공항 이름만, 도착은 도시 이름에 공항을 붙인다(와이어프레임 모양). 공항을 모르면 도시 이름만, 공항이 하나고
   * 이름이 도시와 같으면 도시 이름만 쓴다.
   */
  static String route(City origin, City destination) {
    List<String> from = AirportNames.namesOfCity(origin.code());
    List<String> to = AirportNames.namesOfCity(destination.code());
    String fromText = from.isEmpty() ? origin.nameKo() : String.join(", ", from);
    String toText =
        to.isEmpty() || to.equals(List.of(destination.nameKo()))
            ? destination.nameKo()
            : destination.nameKo() + " (" + String.join(", ", to) + ")";
    return fromText + " → " + toText;
  }

  /** 구간 줄 표식. 출발지를 추정했으면 그것을, 추가 도시를 뺐으면 그것을, 아니면 공항을 여럿 함께 찾을 때 "가까운 공항 포함". */
  private static String routeMark(SearchCriteria criteria, List<String> assumptions) {
    if (mentions(assumptions, "출발지")) {
      return MARK_ORIGIN_GUESSED;
    }
    if (mentions(assumptions, "추가 도시")) {
      return MARK_CITIES_SKIPPED;
    }
    boolean nearby =
        AirportNames.namesOfCity(criteria.origin().code()).size() > 1
            || AirportNames.namesOfCity(criteria.destination().code()).size() > 1;
    return nearby ? MARK_NEARBY_AIRPORTS : null;
  }

  /** "12.20 (일), 오전 06:00 ~ 12:00". 날짜가 범위면 "12.19 (토) ~ 12.21 (월), …". 시간대가 없으면 날짜만. */
  private static String departure(SearchCriteria criteria, LocalDate from, LocalDate to) {
    String dates = from.equals(to) ? date(from) : date(from) + " ~ " + date(to);
    if (criteria.departureTimeFrom() == null) {
      return dates;
    }
    return dates
        + ", "
        + periodName(criteria.departurePeriod())
        + criteria.departureTimeFrom()
        + " ~ "
        + criteria.departureTimeTo();
  }

  private static String periodName(String period) {
    if (period == null) {
      return "";
    }
    return switch (period) {
      case "morning" -> "오전 ";
      case "afternoon" -> "오후 ";
      case "evening" -> "저녁 ";
      default -> "";
    };
  }

  /** "12.20 (일)". */
  static String date(LocalDate date) {
    return date.format(DATE)
        + " ("
        + date.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN)
        + ")";
  }

  private static String won(long amount) {
    return String.format(Locale.KOREA, "%,d원", amount);
  }

  /** resolver가 남긴 안내 중 {@code keyword}가 들어간 것이 있는지. */
  private static boolean mentions(List<String> assumptions, String keyword) {
    return assumptions.stream().anyMatch(a -> a.contains(keyword));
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
