package com.trupass.core.domain.search.entity.enums;

/**
 * 검색 중 화면의 4단계. 항공과 숙소는 동시에 찾으므로 {@code FLIGHT}는 "항공을 기다리는 중", {@code STAY}는 "항공은 끝났고 숙소를 기다리는
 * 중"이다.
 */
public enum ProgressStep {
  PARSING,
  FLIGHT,
  STAY,
  SUMMARY
}
