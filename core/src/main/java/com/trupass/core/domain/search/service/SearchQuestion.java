package com.trupass.core.domain.search.service;

import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 검색을 이어 가려고 사용자에게 묻는 질문 하나. {@code search_versions.pending_questions}에 JSON으로 저장하므로, 이름을 바꾸면 기다리던
 * 질문을 읽지 못한다.
 *
 * @param text 화면에 그대로 보여 줄 문장.
 * @param choices 고를 수 있는 답. 고르지 않고 직접 넣어도 된다.
 */
public record SearchQuestion(Kind kind, String text, List<Choice> choices) {
  public enum Kind {
    DESTINATION,
    DATES,
    TRAVELERS
  }

  /** 선택지 하나. 질문 종류에 맞는 값만 채운다. */
  public record Choice(
      String label,
      @Nullable String destinationCityCode,
      @Nullable LocalDate departureDate,
      @Nullable LocalDate returnDate,
      @Nullable Integer travelers) {

    static Choice destination(CityCatalog.City city) {
      return new Choice(city.nameKo(), city.code(), null, null, null);
    }

    static Choice dates(String label, LocalDate departure, LocalDate returnDate) {
      return new Choice(label, null, departure, returnDate, null);
    }

    static Choice travelers(int count) {
      return new Choice(count + "명", null, null, null, count);
    }
  }
}
