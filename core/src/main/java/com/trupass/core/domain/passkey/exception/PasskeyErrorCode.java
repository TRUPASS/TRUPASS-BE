package com.trupass.core.domain.passkey.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 패스키 등록 · 재확인(step-up) 에러. 401은 쓰지 않는다(FE가 401을 세션 만료로 처리한다). */
public enum PasskeyErrorCode implements BaseErrorCode {
  CHALLENGE_NOT_FOUND(HttpStatus.BAD_REQUEST, "PASSKEY400_1", "확인 시간이 지났습니다. 다시 시도해 주세요."),
  VERIFICATION_FAILED(HttpStatus.BAD_REQUEST, "PASSKEY400_2", "패스키를 확인하지 못했습니다."),
  NO_PASSKEY(HttpStatus.FORBIDDEN, "PASSKEY403_1", "등록된 패스키가 없습니다. 패스키를 먼저 등록해 주세요."),
  STEP_UP_REQUIRED(HttpStatus.FORBIDDEN, "PASSKEY403_2", "본인 확인이 필요합니다."),
  STEP_UP_INVALID(HttpStatus.FORBIDDEN, "PASSKEY403_3", "본인 확인이 만료되었거나 유효하지 않습니다."),
  RECENT_LOGIN_REQUIRED(HttpStatus.FORBIDDEN, "PASSKEY403_4", "보안을 위해 다시 로그인한 뒤 패스키를 등록해 주세요."),
  APPROVER_TOO_NEW(
      HttpStatus.FORBIDDEN,
      "PASSKEY403_5",
      "최근에 등록한 패스키로는 다른 패스키를 삭제할 수 없습니다. 먼저 등록한 패스키로 확인해 주세요."),
  /** 패스키가 없는 사용자의 탈퇴. 첫 패스키 등록과 같은 관문(검증된 최근 로그인)을 통과해야 한다. */
  RECENT_LOGIN_REQUIRED_FOR_WITHDRAW(
      HttpStatus.FORBIDDEN, "PASSKEY403_6", "보안을 위해 다시 로그인한 뒤 진행해 주세요."),
  RECENT_LOGIN_REQUIRED_FOR_RESET(
      HttpStatus.FORBIDDEN, "PASSKEY403_7", "보안을 위해 다시 로그인한 뒤 패스키를 초기화해 주세요."),
  PASSKEY_NOT_FOUND(HttpStatus.NOT_FOUND, "PASSKEY404_1", "패스키를 찾을 수 없습니다."),
  RESET_NOT_FOUND(HttpStatus.NOT_FOUND, "PASSKEY404_2", "진행 중인 패스키 초기화 요청이 없습니다. 다시 요청해 주세요."),
  ALREADY_REGISTERED(HttpStatus.CONFLICT, "PASSKEY409_1", "이미 등록된 패스키입니다."),
  LIMIT_EXCEEDED(HttpStatus.CONFLICT, "PASSKEY409_2", "패스키는 10개까지 등록할 수 있습니다."),
  RESET_WAITING(HttpStatus.CONFLICT, "PASSKEY409_3", "아직 패스키를 초기화할 수 없습니다. 안내한 시각 뒤에 다시 시도해 주세요."),
  RESET_LIMIT(HttpStatus.TOO_MANY_REQUESTS, "PASSKEY429_1", "초기화 요청이 많습니다. 하루 뒤에 다시 시도해 주세요."),
  STORE_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "PASSKEY503_1", "지금은 본인 확인을 할 수 없습니다. 잠시 뒤 다시 시도해 주세요."),
  NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "PASSKEY503_2", "지금은 본인 확인 기능을 사용할 수 없습니다."),
  /** 메일이 실제로 나가지 않는 서버(clients.mail=mock)이거나 패스키 설정이 없다. */
  RESET_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "PASSKEY503_3", "지금은 패스키 초기화를 할 수 없습니다."),
  RESET_MAIL_FAILED(
      HttpStatus.SERVICE_UNAVAILABLE, "PASSKEY503_4", "안내 메일을 보내지 못했습니다. 잠시 뒤 다시 시도해 주세요.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  PasskeyErrorCode(HttpStatus status, String code, String message) {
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
