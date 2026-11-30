package com.trupass.core.domain.place.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/**
 * 장소 추천 검색 에러. 웹 근거·후기 검색이 실패해도 장소 검색 전체를 실패로 돌리지 않는다. service가 잡아서 안내 문장({@code notices})으로 바꾸고 장소
 * 데이터만으로 결과를 낸다.
 */
public enum PlaceErrorCode implements BaseErrorCode {
  UNSUPPORTED_CITY(HttpStatus.UNPROCESSABLE_CONTENT, "PLACE422_1", "아직 지원하지 않는 도시입니다."),
  PLACES_NOT_LOADED(HttpStatus.NOT_FOUND, "PLACE404_1", "이 도시의 장소 데이터가 아직 없습니다."),
  UNKNOWN_ENGINE(
      HttpStatus.BAD_REQUEST, "PLACE400_1", "사용할 수 없는 웹 검색 엔진입니다. 키나 주소가 설정된 엔진만 고를 수 있습니다."),
  WEB_SEARCH_FAILED(HttpStatus.BAD_GATEWAY, "PLACE502_1", "웹 검색에 실패했습니다."),
  REVIEW_SEARCH_FAILED(HttpStatus.BAD_GATEWAY, "PLACE502_2", "후기 검색에 실패했습니다."),
  SEARCH_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "PLACE503_1", "검색 API 키나 주소가 설정되지 않았습니다."),
  SEARCH_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "PLACE504_1", "검색 응답이 늦어지고 있습니다.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  PlaceErrorCode(HttpStatus status, String code, String message) {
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
