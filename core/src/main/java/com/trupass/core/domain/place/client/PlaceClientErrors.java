package com.trupass.core.domain.place.client;

import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;
import org.springframework.web.client.RestClientException;

/**
 * 장소 검색 client가 HTTP 호출 예외를 에러 코드로 바꾸는 규칙. 연결 거부·DNS·TLS 오류도 {@code ResourceAccessException}으로 오므로
 * 예외 종류만으로는 시간 초과를 가릴 수 없다. 원인을 따라가 시간 초과일 때만 {@code PLACE504_1}로 본다.
 */
public final class PlaceClientErrors {
  private PlaceClientErrors() {}

  /** 원인 사슬에 시간 초과가 있으면 true. */
  public static boolean isTimeout(Throwable error) {
    for (Throwable e = error; e != null; e = e.getCause()) {
      if (e instanceof HttpTimeoutException
          || e instanceof SocketTimeoutException
          || e instanceof TimeoutException) {
        return true;
      }
      if (e.getCause() == e) {
        break;
      }
    }
    return false;
  }

  /** 시간 초과면 {@code PLACE504_1}, 아니면 {@code failure}. */
  public static GeneralException toException(RestClientException error, PlaceErrorCode failure) {
    return toException(error, failure, PlaceErrorCode.SEARCH_TIMEOUT);
  }

  /** 시간 초과면 {@code timeout}, 아니면 {@code failure}. */
  public static GeneralException toException(
      RestClientException error, PlaceErrorCode failure, PlaceErrorCode timeout) {
    return new GeneralException(isTimeout(error) ? timeout : failure, error);
  }
}
