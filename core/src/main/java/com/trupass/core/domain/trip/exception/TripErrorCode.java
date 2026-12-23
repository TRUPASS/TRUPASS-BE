package com.trupass.core.domain.trip.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 여행 요청·패키지 조합 에러. */
public enum TripErrorCode implements BaseErrorCode {
  /** 없거나 남의 여행이거나 예약이 끝나지 않은 주문이다. */
  TRIP_NOT_FOUND(HttpStatus.NOT_FOUND, "TRIP404_1", "여행을 찾을 수 없습니다."),
  /** 공유 링크가 없거나, 끊었거나, 여행을 취소했거나, 기간이 지났다. 어느 쪽인지 알려 주지 않는다. */
  SHARE_NOT_FOUND(HttpStatus.NOT_FOUND, "TRIP404_2", "공유가 끝났거나 없는 일정입니다."),
  NOT_SHAREABLE(HttpStatus.CONFLICT, "TRIP409_2", "예약이 확정됐고 끝난 지 7일이 지나지 않은 여행만 공유할 수 있습니다."),
  /** 취소했거나 취소하는 중이거나 확인 중인 여행은 캘린더에 담지 않는다. */
  CALENDAR_NOT_CONFIRMED(HttpStatus.CONFLICT, "TRIP409_1", "예약이 확정된 여행만 캘린더에 담을 수 있습니다."),
  AGENT_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "TRIP503_1", "지금은 AI 추천을 할 수 없습니다. 잠시 후 다시 시도해 주세요."),
  AGENT_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "TRIP504_1", "AI 추천이 늦어지고 있습니다. 잠시 후 다시 시도해 주세요."),
  INVALID_PACKAGE(HttpStatus.BAD_GATEWAY, "TRIP502_1", "AI 추천 결과를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  TripErrorCode(HttpStatus status, String code, String message) {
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
