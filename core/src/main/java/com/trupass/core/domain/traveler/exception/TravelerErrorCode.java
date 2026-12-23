package com.trupass.core.domain.traveler.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 여행자(탑승객 · 투숙객) 에러. */
public enum TravelerErrorCode implements BaseErrorCode {
  INVALID_BIRTH_DATE(HttpStatus.BAD_REQUEST, "TRAVELER400_1", "생년월일이 올바르지 않습니다."),
  PASSPORT_EXPIRED(HttpStatus.BAD_REQUEST, "TRAVELER400_2", "유효기간이 지난 여권입니다."),
  TRAVELER_NOT_FOUND(HttpStatus.NOT_FOUND, "TRAVELER404_1", "여행자를 찾을 수 없습니다."),
  SELF_ALREADY_REGISTERED(HttpStatus.CONFLICT, "TRAVELER409_1", "본인 정보는 하나만 등록할 수 있습니다."),
  TOO_MANY_TRAVELERS(HttpStatus.CONFLICT, "TRAVELER409_2", "여행자는 최대 10명까지 등록할 수 있습니다.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  TravelerErrorCode(HttpStatus status, String code, String message) {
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
