package com.trupass.core.domain.search.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 선택한 조합(GET·PUT …/combination) 에러. */
public enum CombinationErrorCode implements BaseErrorCode {
  COMBINATION_NOT_FOUND(
      HttpStatus.NOT_FOUND, "COMBINATION404_1", "선택한 조합이 없습니다. 검색이 끝난 뒤 다시 확인해 주세요."),
  FLIGHT_OFFER_NOT_IN_SEARCH(HttpStatus.BAD_REQUEST, "COMBINATION400_1", "이 검색 결과에 없는 항공편입니다."),
  STAY_OFFER_NOT_IN_SEARCH(HttpStatus.BAD_REQUEST, "COMBINATION400_2", "이 검색 결과에 없는 숙소입니다."),
  ADDON_NOT_SUPPORTED(HttpStatus.BAD_REQUEST, "COMBINATION400_3", "추가 선택은 아직 지원하지 않습니다."),
  STAY_DATES_MISMATCH(HttpStatus.BAD_REQUEST, "COMBINATION400_4", "고른 숙소의 날짜가 항공 일정과 맞지 않습니다."),
  SEARCH_NOT_COMPLETED(HttpStatus.CONFLICT, "COMBINATION409_1", "검색이 끝난 버전에서만 조합을 바꿀 수 있습니다.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  CombinationErrorCode(HttpStatus status, String code, String message) {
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
