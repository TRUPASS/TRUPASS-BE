package com.trupass.core.domain.checkout.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 주문 진행 에러. */
public enum CheckoutErrorCode implements BaseErrorCode {
  INVALID_ITEMS(
      HttpStatus.BAD_REQUEST, "CHECKOUT400_1", "주문 항목이 올바르지 않습니다. 판매자마다 한 항목씩, 1~5개를 보내 주세요."),
  CHECKOUT_NOT_FOUND(HttpStatus.NOT_FOUND, "CHECKOUT404_1", "주문을 찾을 수 없습니다."),
  INVALID_STATUS(HttpStatus.CONFLICT, "CHECKOUT409_1", "현재 주문 상태에서 할 수 없는 요청입니다."),
  AMOUNT_MISMATCH(HttpStatus.CONFLICT, "CHECKOUT409_2", "확정된 금액과 요청 금액이 다릅니다."),
  ALREADY_RUNNING(HttpStatus.CONFLICT, "CHECKOUT409_3", "진행 중인 주문이 있습니다. 끝난 뒤 다시 시도해 주세요."),
  PAYMENT_CANCEL_UNSUPPORTED(
      HttpStatus.SERVICE_UNAVAILABLE,
      "CHECKOUT503_1",
      "지금 결제사 설정으로는 실패한 주문을 되돌릴 수 없어 주문을 시작할 수 없습니다."),
  NEEDS_MANUAL_REVIEW(
      HttpStatus.INTERNAL_SERVER_ERROR, "CHECKOUT500_1", "자동 되돌리기에 실패해 수동 확인이 필요합니다.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  CheckoutErrorCode(HttpStatus status, String code, String message) {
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
