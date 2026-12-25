package com.trupass.core.domain.mandate.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 사용자 서명(Mandate) 검증·보관 에러. */
public enum MandateErrorCode implements BaseErrorCode {
  INVALID_VALIDITY(HttpStatus.BAD_REQUEST, "MANDATE400_1", "유효기간은 오늘부터 1년 이내로 정해 주세요."),
  /**
   * 패스키 서명을 확인하지 못했다(형식 오류, 내 패스키가 아님, challenge 불일치 등). 401이면 FE가 토큰을 갱신하고 같은 요청을 다시 보내는데, 서명 요청은
   * 첫 요청에서 이미 써서 원인이 410으로 가려진다. 그래서 400이다.
   */
  INVALID_SIGNATURE(HttpStatus.BAD_REQUEST, "MANDATE400_2", "서명을 확인하지 못했습니다. 다시 서명해 주세요."),
  /** 결제 권한이 없거나 남의 것이다. 있는지 없는지 드러내지 않으려고 둘을 구분하지 않는다. */
  MANDATE_NOT_FOUND(HttpStatus.NOT_FOUND, "MANDATE404_1", "결제 권한을 찾을 수 없습니다."),
  /** 결제할 때 쓸 유효한 결제 권한이 없다(미등록 · 만료 · 폐기). */
  NO_USABLE_MANDATE(
      HttpStatus.NOT_FOUND, "MANDATE404_2", "사용할 수 있는 결제 권한이 없습니다. 결제 권한을 먼저 등록해 주세요."),
  /** 이미 폐기됐거나 유효기간이 지난 권한이라 폐기할 것이 없다. */
  MANDATE_ALREADY_CLOSED(HttpStatus.CONFLICT, "MANDATE409_1", "이미 폐기되거나 만료된 결제 권한입니다."),
  /** 유효한 결제 권한은 있지만 승인 방식이 자동 결제가 아니다. 승인 방식은 서명한 뒤 바꿀 수 없다. */
  AUTO_PAYMENT_NOT_ALLOWED(
      HttpStatus.CONFLICT, "MANDATE409_2", "지금 결제 권한은 자동 결제를 허락하지 않습니다. 폐기하고 자동 결제로 다시 등록해 주세요."),
  /** 결제 권한이 허락하지 않은 항목(항공 · 숙소 · 체험)이 주문에 있다. */
  CATEGORY_NOT_ALLOWED(
      HttpStatus.UNPROCESSABLE_CONTENT, "MANDATE422_1", "결제 권한에서 허용하지 않은 항목이 있습니다."),
  /** 주문 금액이 결제 권한의 1회 한도를 넘는다. */
  PER_PAYMENT_LIMIT_EXCEEDED(
      HttpStatus.UNPROCESSABLE_CONTENT, "MANDATE422_2", "결제 권한의 1회 결제 한도를 넘었습니다."),
  /** 이번 달 결제 금액에 이 주문을 더하면 결제 권한의 월 한도를 넘는다. */
  MONTHLY_LIMIT_EXCEEDED(
      HttpStatus.UNPROCESSABLE_CONTENT, "MANDATE422_3", "결제 권한의 이번 달 결제 한도를 넘었습니다."),
  /** 결제 권한의 한도는 원화다. 원화가 아닌 주문은 한도와 비교할 수 없다. */
  CURRENCY_NOT_SUPPORTED(
      HttpStatus.UNPROCESSABLE_CONTENT, "MANDATE422_4", "결제 권한으로는 원화 결제만 할 수 있습니다."),
  /** 서명 요청이 없다(만료, 이미 씀, 새 요청으로 바뀜, 다른 로그인 세션). 서명 준비부터 다시 한다. */
  SIGNING_REQUEST_EXPIRED(HttpStatus.GONE, "MANDATE410_1", "서명 요청이 만료됐습니다. 다시 시도해 주세요."),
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
