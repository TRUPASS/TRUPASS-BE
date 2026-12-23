package com.trupass.core.domain.auth.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/**
 * 로그인·토큰 에러. access token 자체가 없거나 틀린 경우는 {@code COMMON401}/{@code COMMON401_1}이다.
 *
 * <p>{@code AUTH401_3}은 모르는 · 폐기된 · 재사용된 refresh token이고, {@code AUTH401_4}는 멀쩡한 토큰이 수명(미사용 만료 · 세션
 * 절대 만료)을 넘긴 경우다. 어느 쪽이든 다시 로그인해야 한다.
 */
public enum AuthErrorCode implements BaseErrorCode {
  INVALID_GOOGLE_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH401_1", "Google 인증 정보가 올바르지 않습니다."),
  GOOGLE_EMAIL_NOT_VERIFIED(HttpStatus.UNAUTHORIZED, "AUTH401_2", "Google 계정 이메일이 인증되지 않았습니다."),
  INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH401_3", "refresh token이 올바르지 않거나 만료됐습니다."),
  SESSION_EXPIRED(HttpStatus.UNAUTHORIZED, "AUTH401_4", "세션이 만료되었습니다. 다시 로그인해 주세요."),
  GOOGLE_LOGIN_NOT_CONFIGURED(
      HttpStatus.INTERNAL_SERVER_ERROR, "AUTH500_1", "Google 로그인 설정(client ID)이 없습니다."),
  GOOGLE_UNAVAILABLE(
      HttpStatus.BAD_GATEWAY, "AUTH502_1", "Google 인증 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.");

  private final HttpStatus status;
  private final String code;
  private final String message;

  AuthErrorCode(HttpStatus status, String code, String message) {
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
