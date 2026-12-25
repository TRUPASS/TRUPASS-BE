package com.trupass.core.domain.autopayment.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** AI 자동 결제 에러. */
public enum AutoPaymentErrorCode implements BaseErrorCode {
  /** 한 사람에 하나만 기다릴 수 있다. 먼저 것을 멈추면 켤 수 있다. */
  ALREADY_WAITING(HttpStatus.CONFLICT, "AUTOPAY409_1", "이미 기다리는 자동 결제가 있습니다. 먼저 멈춘 뒤 다시 켜 주세요."),
  /** 기능을 끈 서버이거나, 이 회원에게 열지 않았거나, 안내 메일을 보낼 수 없는 설정이다. */
  UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AUTOPAY503_1", "지금은 자동 결제를 켤 수 없습니다.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  AutoPaymentErrorCode(HttpStatus status, String code, String message) {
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
