package com.trupass.core.domain.document.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 여행 문서 · 메일 에러 코드. 메일 발송 코드({@code 502}, {@code 503})는 발송 기록에만 남고 API로는 나가지 않는다. */
public enum DocumentErrorCode implements BaseErrorCode {
  /** 결제가 밖에서 취소됐거나 예약 취소를 끝내지 못해 확인 중인 예약이다. 틀린 내용이 될 수 있어 문서를 만들지 않는다. */
  UNDER_REVIEW(HttpStatus.CONFLICT, "DOCUMENT409_1", "확인 중인 예약이라 문서를 받을 수 없습니다."),
  /** 취소하는 중이다. 끝나면 환불 내역이 있는 영수증을 받을 수 있다. */
  CANCELLING(HttpStatus.CONFLICT, "DOCUMENT409_2", "취소하는 중이라 지금은 문서를 받을 수 없습니다."),
  /** 취소한 여행의 확정서를 달라고 했다. */
  CANCELLED(HttpStatus.CONFLICT, "DOCUMENT409_3", "취소한 여행은 결제 영수증만 받을 수 있습니다."),
  /** 출발 전 안내 메일을 보내지 못한 채 출발했다. API 응답으로는 나가지 않는다. */
  REMINDER_TOO_LATE(HttpStatus.CONFLICT, "DOCUMENT409_4", "이미 출발한 여행입니다."),
  RESEND_LIMIT(HttpStatus.TOO_MANY_REQUESTS, "DOCUMENT429_1", "메일은 하루에 5번까지 다시 보낼 수 있습니다."),
  /** 발송 서비스가 이 메일을 거절했다. 다시 보내도 같다. */
  MAIL_REJECTED(HttpStatus.BAD_GATEWAY, "DOCUMENT502_1", "메일 발송이 거절됐습니다."),
  /** 발송 서비스에 닿지 못했거나 지금은 보낼 수 없다. 나중에 다시 보낸다. */
  MAIL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "DOCUMENT503_1", "지금은 메일을 보낼 수 없습니다.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  DocumentErrorCode(HttpStatus status, String code, String message) {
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
