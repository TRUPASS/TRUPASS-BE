package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.service.CityCatalog.City;
import com.trupass.core.domain.search.service.SearchQuestion.Choice;
import com.trupass.core.domain.search.service.SearchQuestion.Kind;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.springframework.stereotype.Component;

/**
 * AI가 해석한 조건에서 검색을 이어 가려면 물어야 할 것을 고른다. 질문과 선택지는 규칙으로 만들고 AI를 부르지 않는다.
 *
 * <p>목적지나 여행 날짜 때문에 검색할 수 없을 때만 묻는다. 그때 돌아오는 날과 인원도 비어 있으면 함께 묻는다. 그 둘만 비어 있으면 묻지 않고 {@link
 * SearchCriteriaResolver}의 기본값으로 검색한다. 답을 받아도 검색할 수 없는 조건(인원 초과, 출발지와 같은 목적지)이면 묻지 않는다.
 */
@Component
public class SearchQuestionPlanner {
  private static final int[] TRIP_NIGHTS = {1, 2, 3};
  private static final int[] WEEKENDS_AHEAD = {0, 1, 4};
  private static final int TRAVELER_CHOICES = 4;

  private final CityCatalog cities;
  private final SearchCriteriaResolver resolver;

  public SearchQuestionPlanner(CityCatalog cities, SearchCriteriaResolver resolver) {
    this.cities = cities;
    this.resolver = resolver;
  }

  /** 물어야 할 질문. 목적지 → 날짜 → 인원 순으로 최대 3개이고, 물을 것이 없으면 빈 목록이다. */
  public List<SearchQuestion> plan(AgentClientResDTO.Requirements requirements, LocalDate today) {
    Integer travelers = requirements.travelers();
    if (travelers != null && travelers > SearchCriteriaResolver.MAX_TRAVELERS) {
      return List.of();
    }
    LocalDate departure = requirements.departureDate();
    LocalDate returnDate = requirements.returnDate();
    Optional<City> destination = cities.find(requirements.destination());
    City origin = resolver.origin(requirements);
    if (destination.filter(city -> city.code().equals(origin.code())).isPresent()) {
      return List.of();
    }
    boolean datesUsable =
        departure != null
            && !departure.isBefore(today)
            && (returnDate == null || returnDate.isAfter(departure));
    if (destination.isPresent() && datesUsable) {
      return List.of();
    }

    List<SearchQuestion> questions = new ArrayList<>();
    if (destination.isEmpty()) {
      questions.add(destination(requirements.destination(), origin));
    }
    if (!datesUsable) {
      questions.add(new SearchQuestion(Kind.DATES, datesText(departure), weekends(today)));
    } else if (returnDate == null) {
      questions.add(new SearchQuestion(Kind.DATES, "며칠 동안 여행하세요?", nightsFrom(departure)));
    }
    if (travelers == null) {
      questions.add(
          new SearchQuestion(
              Kind.TRAVELERS,
              "몇 명이 여행하세요?",
              IntStream.rangeClosed(1, TRAVELER_CHOICES).mapToObj(Choice::travelers).toList()));
    }
    return List.copyOf(questions);
  }

  private SearchQuestion destination(String asked, City origin) {
    String text =
        asked == null || asked.isBlank()
            ? "어느 도시로 여행하세요?"
            : "아직 지원하지 않는 도시입니다(" + asked.strip() + "). 어느 도시로 바꿀까요?";
    List<Choice> choices =
        cities.all().stream()
            .filter(city -> !city.code().equals(origin.code()))
            .map(Choice::destination)
            .toList();
    return new SearchQuestion(Kind.DESTINATION, text, choices);
  }

  private static String datesText(LocalDate departure) {
    return departure == null ? "언제 여행하세요?" : "여행 날짜가 지났거나 올바르지 않습니다. 언제 여행하세요?";
  }

  /** 금요일에 떠나는 2박 3일. 오늘이 금요일이면 다음 주 금요일부터 준다(당일 출발을 권하지 않는다). */
  private static List<Choice> weekends(LocalDate today) {
    LocalDate firstFriday = today.with(TemporalAdjusters.next(DayOfWeek.FRIDAY));
    LocalDate thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    List<Choice> choices = new ArrayList<>();
    for (int ahead : WEEKENDS_AHEAD) {
      LocalDate friday = firstFriday.plusWeeks(ahead);
      long weeks = ChronoUnit.WEEKS.between(thisMonday, friday);
      String label = weeks == 0 ? "이번 주말" : weeks == 1 ? "다음 주말" : weeks + "주 뒤 주말";
      choices.add(
          Choice.dates(label, friday, friday.plusDays(SearchCriteriaResolver.DEFAULT_NIGHTS)));
    }
    return choices;
  }

  private static List<Choice> nightsFrom(LocalDate departure) {
    return IntStream.of(TRIP_NIGHTS)
        .mapToObj(nights ->
            Choice.dates(nights + "박 " + (nights + 1) + "일", departure, departure.plusDays(nights)))
        .toList();
  }
}
