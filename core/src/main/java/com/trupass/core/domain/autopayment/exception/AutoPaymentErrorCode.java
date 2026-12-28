package com.trupass.core.domain.autopayment.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** AI 자동 결제 에러. */
public enum AutoPaymentErrorCode implements BaseErrorCode {
  /** 형식이 틀렸거나, 내 패스키가 아니거나, 다른 조건에 한 서명이다. */
  INVALID_SIGNATURE(HttpStatus.BAD_REQUEST, "AUTOPAY400_1", "서명을 확인하지 못했습니다. 다시 서명해 주세요."),
  /** 없거나 남의 자동 결제다. */
  AUTO_PAYMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "AUTOPAY404_1", "자동 결제를 찾을 수 없습니다."),
  /** 메일 링크의 토큰이 틀렸거나, 탈퇴해 지웠다. */
  CANCEL_LINK_NOT_FOUND(HttpStatus.NOT_FOUND, "AUTOPAY404_2", "쓸 수 없는 링크입니다."),
  /** 없거나 남의 조건부 자동 결제다. */
  PRICE_WATCH_NOT_FOUND(HttpStatus.NOT_FOUND, "AUTOPAY404_3", "조건부 자동 결제를 찾을 수 없습니다."),
  /** 한 사람에 하나만 기다릴 수 있다. 먼저 것을 멈추면 켤 수 있다. */
  ALREADY_WAITING(HttpStatus.CONFLICT, "AUTOPAY409_1", "이미 기다리는 자동 결제가 있습니다. 먼저 멈춘 뒤 다시 켜 주세요."),
  /** 결제를 시작했거나 끝났다. 결제를 시작한 뒤에는 멈출 수 없다. */
  ALREADY_PAYING(
      HttpStatus.CONFLICT, "AUTOPAY409_2", "이미 결제가 시작돼 멈출 수 없습니다. 예약이 끝나면 내 여행에서 취소할 수 있습니다."),
  /** 조건부 자동 결제는 한 사람에 하나만 걸 수 있다. */
  ALREADY_WATCHING(
      HttpStatus.CONFLICT, "AUTOPAY409_3", "이미 걸어 둔 조건부 자동 결제가 있습니다. 먼저 멈춘 뒤 다시 걸어 주세요."),
  /** 서명 요청이 없다(만료, 이미 씀, 새 요청으로 바뀜, 다른 로그인 세션). 서명 준비부터 다시 한다. */
  SIGNING_REQUEST_EXPIRED(HttpStatus.GONE, "AUTOPAY410_1", "서명 요청이 만료됐습니다. 다시 시도해 주세요."),
  /** 기다릴 까닭이 없다. 바로 결제하면 된다. */
  TARGET_ALREADY_MET(
      HttpStatus.UNPROCESSABLE_CONTENT, "AUTOPAY422_1", "지금 가격이 이미 목표가 이하입니다. 바로 결제해 주세요."),
  /** 내일보다 이르거나, 30일을 넘거나, 출발일 이후다. */
  INVALID_DEADLINE(
      HttpStatus.UNPROCESSABLE_CONTENT, "AUTOPAY422_2", "기한은 내일부터 30일 안, 출발일 전날까지 정할 수 있습니다."),
  /** 기한 안에 결제 권한이 끝난다. */
  DEADLINE_AFTER_MANDATE(
      HttpStatus.UNPROCESSABLE_CONTENT, "AUTOPAY422_3", "기한이 결제 권한의 유효기간을 넘습니다. 기한을 앞당겨 주세요."),
  /** 검색하는 시각이 밤에 걸린다. 자는 사이 결제될 수 있어 따로 동의받는다. */
  NIGHT_CONSENT_REQUIRED(
      HttpStatus.UNPROCESSABLE_CONTENT,
      "AUTOPAY422_4",
      "밤 11시부터 오전 8시 사이에도 자동으로 결제하는 데 동의해야 이 시간대를 고를 수 있습니다."),
  /** 기능을 끈 서버이거나, 이 회원에게 열지 않았거나, 안내 메일을 보낼 수 없는 설정이다. */
  UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AUTOPAY503_1", "지금은 자동 결제를 켤 수 없습니다."),
  /** 서명 요청 저장소(Redis) 장애. 서명을 확인하지 못한 채 걸 수 없다. */
  SIGNING_STORE_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "AUTOPAY503_2", "지금은 조건부 자동 결제를 걸 수 없습니다. 잠시 뒤 다시 시도해 주세요.");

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
