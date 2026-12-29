package com.trupass.core.domain.search.service;

/** 새 검색 화면의 문장 3개. 앞뒤 공백을 뺀, 저장하는 값 그대로다. */
public record SearchSentences(String flight, String stay, String experience) {
  public SearchSentences {
    flight = flight.strip();
    stay = stay.strip();
    experience = experience.strip();
  }
}
