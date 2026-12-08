package com.trupass.core.domain.mandate.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 사용자 서명(Mandate) 검증·보관 에러. */
public enum MandateErrorCode implements BaseErrorCode {
  INVALID_VALIDITY(HttpStatus.BAD_REQUEST, "MANDATE400_1", "유효기간은 오늘부터 1년 이내로 정해 주세요."),
  INVALID_SIGNATURE(HttpStatus.UNAUTHORIZED, "MANDATE401_1", "서명이 올바르지 않습니다."),
  MANDATE_EXPIRED(HttpStatus.GONE, "MANDATE410_1", "서명 유효 기간이 지났습니다."),
  AUDIT_WRITE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "MANDATE500_1", "서명 원본을 보관하지 못했습니다."),
  /** 서명 요청 저장소(Redis) 장애. 서명 요청 없이 등록을 통과시킬 수 없어서 거절한다. */
  SIGNING_STORE_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "MANDATE503_1", "지금은 결제 권한을 등록할 수 없습니다. 잠시 뒤 다시 시도해 주세요.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  MandateErrorCode(HttpStatus status, String code, String message) {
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
