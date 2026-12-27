package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.search.dto.SearchReqDTO.Answer;
import com.trupass.core.domain.search.service.CityCatalog.City;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO.Requirements;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchAnswersTest {
  private static final LocalDate DEPARTURE = LocalDate.of(2026, 12, 11);
  private static final City OSAKA = new CityCatalog().byCode("OSA").orElseThrow();
  private static final Requirements BASE =
      new Requirements(
          "부산",
          "파리",
          DEPARTURE,
          DEPARTURE.plusDays(3),
          4,
          900_000L,
          "휴식",
          "맛집",
          "편하게",
          4.5,
          List.of("조식"),
          List.of("flight"),
          "morning",
          List.of("교토"));

  @Test
  void 답한_값만_바꾸고_나머지_조건은_그대로_둔다() {
    Requirements merged = SearchAnswers.merge(BASE, OSAKA, new Answer("OSA", null, null, null));

    assertThat(merged)
        .isEqualTo(
            new Requirements(
                "부산",
                "오사카",
                DEPARTURE,
                DEPARTURE.plusDays(3),
                4,
                900_000L,
                "휴식",
                "맛집",
                "편하게",
                4.5,
                List.of("조식"),
                List.of("flight"),
                "morning",
                List.of("교토")));
  }

  @Test
  void 출발일만_새로_받으면_앞의_돌아오는_날은_버린다() {
    LocalDate later = DEPARTURE.plusDays(30);
    Requirements merged = SearchAnswers.merge(BASE, null, new Answer(null, later, null, 2));

    assertThat(merged.departureDate()).isEqualTo(later);
    assertThat(merged.returnDate()).isNull();
    assertThat(merged.travelers()).isEqualTo(2);
    assertThat(merged.destination()).isEqualTo("파리");
  }

  @Test
  void 답한_값만_글로_남긴다() {
    assertThat(SearchAnswers.text(null, new Answer(null, null, null, 2))).isEqualTo("인원 2명");
    assertThat(SearchAnswers.text(OSAKA, new Answer("OSA", DEPARTURE, DEPARTURE.plusDays(2), 2)))
        .isEqualTo("목적지 오사카, 출발일 2026-12-11, 돌아오는 날 2026-12-13, 인원 2명");
  }
}
