package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.service.SearchQuestion.Choice;
import com.trupass.core.domain.search.service.SearchQuestion.Kind;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO.Requirements;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchQuestionPlannerTest {
  /** 수요일. */
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

  private static final LocalDate DEPARTURE = LocalDate.of(2026, 12, 20);

  private final CityCatalog cities = new CityCatalog();
  private final SearchQuestionPlanner planner =
      new SearchQuestionPlanner(cities, new SearchCriteriaResolver(cities));

  private static Requirements requirements(
      String origin, String destination, LocalDate from, LocalDate to, Integer travelers) {
    return new Requirements(
        origin,
        destination,
        from,
        to,
        travelers,
        1_000_000L,
        "휴식",
        null,
        null,
        4.5,
        List.of("조식"),
        null,
        "morning",
        null);
  }

  private List<SearchQuestion> plan(
      String origin, String destination, LocalDate from, LocalDate to, Integer travelers) {
    return planner.plan(requirements(origin, destination, from, to, travelers), TODAY);
  }

  private static List<Kind> kinds(List<SearchQuestion> questions) {
    return questions.stream().map(SearchQuestion::kind).toList();
  }

  @Test
  void 검색할_수_있으면_묻지_않는다() {
    assertThat(plan("서울", "오사카", DEPARTURE, DEPARTURE.plusDays(2), 2)).isEmpty();
  }

  @Test
  void 돌아오는_날과_인원만_없으면_기본값으로_검색하므로_묻지_않는다() {
    assertThat(plan(null, "오사카", DEPARTURE, null, null)).isEmpty();
  }

  @Test
  void 아무것도_모르면_목적지_날짜_인원을_차례로_묻는다() {
    List<SearchQuestion> questions = plan(null, null, null, null, null);

    assertThat(kinds(questions)).containsExactly(Kind.DESTINATION, Kind.DATES, Kind.TRAVELERS);
    assertThat(questions.get(2).choices())
        .extracting(Choice::travelers)
        .containsExactly(1, 2, 3, 4);
  }

  @Test
  void 목적지_선택지는_출발지를_뺀_지원_도시다() {
    SearchQuestion question = plan("부산", null, DEPARTURE, DEPARTURE.plusDays(2), 2).getFirst();

    assertThat(question.choices())
        .extracting(Choice::destinationCityCode)
        .hasSize(cities.codes().size() - 1)
        .contains("SEL", "OSA")
        .doesNotContain("PUS");
  }

  @Test
  void 지원하지_않는_도시면_그_도시를_알리고_다시_묻는다() {
    List<SearchQuestion> questions = plan("서울", "파리", DEPARTURE, DEPARTURE.plusDays(2), 2);

    assertThat(kinds(questions)).containsExactly(Kind.DESTINATION);
    assertThat(questions.getFirst().text()).contains("지원하지 않는", "파리");
  }

  @Test
  void 날짜가_없으면_금요일에_떠나는_주말을_권한다() {
    SearchQuestion question = plan("서울", "오사카", null, null, 2).getFirst();

    assertThat(question.kind()).isEqualTo(Kind.DATES);
    assertThat(question.choices())
        .containsExactly(
            Choice.dates("이번 주말", LocalDate.of(2026, 12, 4), LocalDate.of(2026, 12, 6)),
            Choice.dates("다음 주말", LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 13)),
            Choice.dates("4주 뒤 주말", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 3)));
  }

  @Test
  void 금요일부터는_이번_주말을_권하지_않는다() {
    for (int day : new int[] {4, 5, 6}) {
      SearchQuestion question =
          planner
              .plan(requirements("서울", "오사카", null, null, 2), LocalDate.of(2026, 12, day))
              .getFirst();

      assertThat(question.choices().getFirst())
          .isEqualTo(Choice.dates("다음 주말", LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 13)));
    }
  }

  @Test
  void 지난_날짜나_거꾸로_된_날짜면_다시_묻는다() {
    assertThat(plan("서울", "오사카", TODAY.minusDays(1), null, 2).getFirst().text()).contains("지났거나");
    assertThat(kinds(plan("서울", "오사카", DEPARTURE, DEPARTURE, 2))).containsExactly(Kind.DATES);
    assertThat(plan("서울", "오사카", TODAY, null, 2)).as("오늘 출발은 받는다").isEmpty();
  }

  @Test
  void 목적지를_물을_때_돌아오는_날만_모르면_말한_출발일에서_며칠인지_묻는다() {
    List<SearchQuestion> questions = plan("서울", null, DEPARTURE, null, 2);

    assertThat(kinds(questions)).containsExactly(Kind.DESTINATION, Kind.DATES);
    assertThat(questions.get(1).choices())
        .containsExactly(
            Choice.dates("1박 2일", DEPARTURE, DEPARTURE.plusDays(1)),
            Choice.dates("2박 3일", DEPARTURE, DEPARTURE.plusDays(2)),
            Choice.dates("3박 4일", DEPARTURE, DEPARTURE.plusDays(3)));
  }

  @Test
  void 답을_받아도_검색할_수_없으면_묻지_않는다() {
    assertThat(plan("서울", "오사카", null, null, 10)).isEmpty();
    assertThat(plan("부산", "부산", null, null, 2)).isEmpty();
  }

  @Test
  void 저장한_조건과_질문을_그대로_되살린다() {
    Requirements requirements = requirements("서울", null, DEPARTURE, null, null);
    List<SearchQuestion> questions = planner.plan(requirements, TODAY);

    assertThat(PendingInputJson.requirements(PendingInputJson.write(requirements)))
        .isEqualTo(requirements);
    assertThat(PendingInputJson.questions(PendingInputJson.write(questions))).isEqualTo(questions);
  }
}
