package com.trupass.core.domain.payment.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 사용자 결제 에러. */
public enum PaymentErrorCode implements BaseErrorCode {
  INVALID_CUSTOMER_KEY(HttpStatus.BAD_REQUEST, "PAYMENT400_1", "고객 키가 올바르지 않습니다."),
  PAYMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "PAYMENT404_1", "결제를 찾을 수 없습니다."),
  PAYMENT_METHOD_NOT_FOUND(HttpStatus.NOT_FOUND, "PAYMENT404_2", "결제수단을 찾을 수 없습니다."),
  PAYMENT_METHOD_LINKED_TO_MANDATE(
      HttpStatus.CONFLICT, "PAYMENT409_1", "결제 권한에 연결된 결제수단은 삭제할 수 없습니다. 결제 권한을 먼저 폐기해 주세요."),
  PAYMENT_REJECTED(HttpStatus.UNPROCESSABLE_CONTENT, "PAYMENT422_1", "결제가 승인되지 않았습니다."),
  CANCEL_AMOUNT_EXCEEDED(
      HttpStatus.UNPROCESSABLE_CONTENT, "PAYMENT422_2", "취소 금액이 남은 결제 금액보다 큽니다."),
  BILLING_KEY_REJECTED(HttpStatus.UNPROCESSABLE_CONTENT, "PAYMENT422_3", "카드 등록이 승인되지 않았습니다."),
  CANCEL_CURRENCY_MISMATCH(
      HttpStatus.UNPROCESSABLE_CONTENT, "PAYMENT422_4", "취소 금액의 통화가 결제 통화와 다릅니다."),
  /** 결제사가 취소를 거절했다(취소할 수 없는 결제 · 부분 취소 불가 등). 돈이 돌아갔는지는 결제사 화면에서 확인한다. */
  CANCEL_REJECTED(HttpStatus.UNPROCESSABLE_CONTENT, "PAYMENT422_5", "결제사에서 결제를 취소하지 못했습니다."),
  INVALID_WEBHOOK_SIGNATURE(HttpStatus.UNAUTHORIZED, "PAYMENT401_1", "웹훅 서명이 올바르지 않습니다."),
  PG_UNAVAILABLE(HttpStatus.BAD_GATEWAY, "PAYMENT502_1", "결제사 서버에 오류가 발생했습니다."),
  PG_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "PAYMENT504_1", "결제사 응답 시간이 초과됐습니다.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  PaymentErrorCode(HttpStatus status, String code, String message) {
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
