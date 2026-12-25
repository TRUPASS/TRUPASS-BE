package com.trupass.core.domain.autopayment.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** AI 자동 결제 에러. */
public enum AutoPaymentErrorCode implements BaseErrorCode {
  /** 없거나 남의 자동 결제다. */
  AUTO_PAYMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "AUTOPAY404_1", "자동 결제를 찾을 수 없습니다."),
  /** 메일 링크의 토큰이 틀렸거나, 탈퇴해 지웠다. */
  CANCEL_LINK_NOT_FOUND(HttpStatus.NOT_FOUND, "AUTOPAY404_2", "쓸 수 없는 링크입니다."),
  /** 한 사람에 하나만 기다릴 수 있다. 먼저 것을 멈추면 켤 수 있다. */
  ALREADY_WAITING(HttpStatus.CONFLICT, "AUTOPAY409_1", "이미 기다리는 자동 결제가 있습니다. 먼저 멈춘 뒤 다시 켜 주세요."),
  /** 결제를 시작했거나 끝났다. 결제를 시작한 뒤에는 멈출 수 없다. */
  ALREADY_PAYING(
      HttpStatus.CONFLICT, "AUTOPAY409_2", "이미 결제가 시작돼 멈출 수 없습니다. 예약이 끝나면 내 여행에서 취소할 수 있습니다."),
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
