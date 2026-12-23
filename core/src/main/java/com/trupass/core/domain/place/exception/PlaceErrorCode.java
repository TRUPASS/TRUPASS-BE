package com.trupass.core.domain.place.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/**
 * 장소 추천 에러. 웹 근거·후기 검색이나 AI 장소 선정이 실패해도 장소 추천 전체를 실패로 돌리지 않는다. service가 잡아서 안내 문장({@code
 * notices})으로 바꾸고 장소 데이터와 규칙 순위만으로 결과를 낸다.
 */
public enum PlaceErrorCode implements BaseErrorCode {
  UNSUPPORTED_CITY(HttpStatus.UNPROCESSABLE_CONTENT, "PLACE422_1", "아직 지원하지 않는 도시입니다."),
  STAY_LOCATION_MISSING(
      HttpStatus.UNPROCESSABLE_CONTENT, "PLACE422_2", "고른 숙소의 위치 정보가 없어 주변 장소를 찾을 수 없습니다."),
  PLACES_NOT_LOADED(HttpStatus.NOT_FOUND, "PLACE404_1", "이 도시의 장소 데이터가 아직 없습니다."),
  RECOMMENDATION_NOT_FOUND(
      HttpStatus.NOT_FOUND, "PLACE404_2", "아직 장소 추천이 없습니다. 먼저 장소 추천을 요청해 주세요."),
  UNKNOWN_ENGINE(
      HttpStatus.BAD_REQUEST, "PLACE400_1", "사용할 수 없는 웹 검색 엔진입니다. 키나 주소가 설정된 엔진만 고를 수 있습니다."),
  WEB_SEARCH_FAILED(HttpStatus.BAD_GATEWAY, "PLACE502_1", "웹 검색에 실패했습니다."),
  REVIEW_SEARCH_FAILED(HttpStatus.BAD_GATEWAY, "PLACE502_2", "후기 검색에 실패했습니다."),
  SELECTION_FAILED(HttpStatus.BAD_GATEWAY, "PLACE502_3", "AI 장소 선정에 실패했습니다."),
  PHOTO_SEARCH_FAILED(HttpStatus.BAD_GATEWAY, "PLACE502_4", "장소 사진 검색에 실패했습니다."),
  /** 평점 · 도보 경로를 받지 못했다. 화면으로는 나가지 않는다(그 값만 비운다). */
  MAP_INFO_FAILED(HttpStatus.BAD_GATEWAY, "PLACE502_5", "지도 정보를 가져오지 못했습니다."),
  SEARCH_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "PLACE503_1", "검색 API 키나 주소가 설정되지 않았습니다."),
  SEARCH_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "PLACE504_1", "검색 응답이 늦어지고 있습니다."),
  SELECTION_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "PLACE504_2", "AI 장소 선정 응답이 늦어지고 있습니다."),
  RECOMMENDATION_CONFLICT(HttpStatus.CONFLICT, "PLACE409_1", "장소 추천을 만들고 있습니다. 잠시 후 다시 시도해 주세요."),
  RATE_LIMITED(
      HttpStatus.TOO_MANY_REQUESTS, "PLACE429_1", "오늘 장소 추천을 요청할 수 있는 횟수를 모두 썼습니다. 내일 다시 시도해 주세요.");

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
