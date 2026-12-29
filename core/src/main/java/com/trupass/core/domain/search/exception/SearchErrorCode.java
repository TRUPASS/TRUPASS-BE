package com.trupass.core.domain.search.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 검색(시작·진행·취소·조회)과 항공·숙소 검색, 추천 조합 에러. */
public enum SearchErrorCode implements BaseErrorCode {
  SEARCH_NOT_FOUND(HttpStatus.NOT_FOUND, "SEARCH404_1", "검색을 찾을 수 없습니다."),
  VERSION_NOT_FOUND(HttpStatus.NOT_FOUND, "SEARCH404_2", "검색 버전을 찾을 수 없습니다."),
  SEARCH_IN_PROGRESS(
      HttpStatus.CONFLICT, "SEARCH409_1", "이미 진행 중인 검색이 있습니다. 끝나거나 취소한 뒤 다시 시작해 주세요."),
  SEARCH_ALREADY_FINISHED(HttpStatus.CONFLICT, "SEARCH409_2", "이미 끝난 검색입니다."),
  ANSWER_NOT_NEEDED(HttpStatus.CONFLICT, "SEARCH409_3", "답을 기다리는 검색이 아닙니다. 검색 상태를 다시 확인해 주세요."),
  /** 조건을 저장하기 전에 끝난 옛 검색이다. */
  CRITERIA_NOT_SAVED(
      HttpStatus.CONFLICT, "SEARCH409_4", "오래된 검색이라 같은 조건으로 다시 찾을 수 없습니다. 새로 검색해 주세요."),
  ANSWER_EXPIRED(HttpStatus.GONE, "SEARCH410_1", "답변을 기다리는 시간이 지났습니다. 다시 검색해 주세요."),
  SEARCH_RATE_LIMITED(
      HttpStatus.TOO_MANY_REQUESTS, "SEARCH429_1", "오늘 검색할 수 있는 횟수를 모두 썼습니다. 내일 다시 시도해 주세요."),
  SEARCH_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "SEARCH500_1", "검색 중 문제가 생겼습니다. 다시 시도해 주세요."),
  SEARCH_INTERRUPTED(
      HttpStatus.INTERNAL_SERVER_ERROR, "SEARCH500_2", "서버가 다시 시작되어 검색이 중단되었습니다. 다시 시도해 주세요."),
  UNSUPPORTED_DESTINATION(HttpStatus.UNPROCESSABLE_CONTENT, "SEARCH422_1", "아직 지원하지 않는 도시입니다."),
  DESTINATION_REQUIRED(
      HttpStatus.UNPROCESSABLE_CONTENT, "SEARCH422_4", "목적지를 알 수 없습니다. 가고 싶은 도시를 적어 주세요."),
  SAME_CITY(HttpStatus.UNPROCESSABLE_CONTENT, "SEARCH422_5", "출발지와 목적지가 같습니다."),
  TOO_MANY_TRAVELERS(HttpStatus.UNPROCESSABLE_CONTENT, "SEARCH422_6", "한 번에 9명까지 검색할 수 있습니다."),
  DEPARTURE_DATE_REQUIRED(
      HttpStatus.UNPROCESSABLE_CONTENT, "SEARCH422_2", "출발 날짜를 알 수 없습니다. 날짜를 함께 적어 주세요."),
  INVALID_TRIP_DATES(
      HttpStatus.UNPROCESSABLE_CONTENT, "SEARCH422_3", "여행 날짜가 올바르지 않습니다(지난 날짜이거나 돌아오는 날이 더 빠름)."),
  NO_FLIGHT_FOUND(HttpStatus.NOT_FOUND, "SEARCH404_3", "조건에 맞는 항공편이 없습니다."),
  NO_STAY_FOUND(HttpStatus.NOT_FOUND, "SEARCH404_4", "조건에 맞는 숙소가 없습니다."),
  FLIGHT_SEARCH_FAILED(HttpStatus.BAD_GATEWAY, "SEARCH502_1", "항공권을 검색하지 못했습니다. 잠시 후 다시 시도해 주세요."),
  STAY_SEARCH_FAILED(HttpStatus.BAD_GATEWAY, "SEARCH502_2", "숙소를 검색하지 못했습니다. 잠시 후 다시 시도해 주세요."),
  SEARCH_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH503_1", "지금은 검색할 수 없습니다."),
  SEARCH_BUSY(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH503_2", "지금 검색이 몰려 있습니다. 잠시 후 다시 시도해 주세요."),
  SEARCH_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "SEARCH504_1", "검색이 늦어지고 있습니다. 잠시 후 다시 시도해 주세요.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  SearchErrorCode(HttpStatus status, String code, String message) {
    this.status = status;
    this.code = code;
    this.message = message;
  }

  @Override
  public HttpStatus getStatus() {
    return status;
  }

  @Override
  public String getCode() {
    return code;
  }

  @Override
  public String getMessage() {
    return message;
  }
}
