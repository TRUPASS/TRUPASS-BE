package com.trupass.core.domain.merchant.client.supplier;

import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.function.Supplier;
import org.springframework.web.client.RestClientException;

/** 공급사 호출 실패를 나누는 도우미. 결과를 모르는 실패는 {@code TIMEOUT} · {@code UNAVAILABLE}, 나머지는 확실한 거절이다. */
public final class SupplierErrors {
  private SupplierErrors() {}

  /** 처리됐는지 모르는 실패인가. */
  public static boolean unknown(GeneralException error) {
    return error.getErrorCode() == MerchantErrorCode.TIMEOUT
        || error.getErrorCode() == MerchantErrorCode.UNAVAILABLE;
  }

  /**
   * 예약 · 결제를 보내기 전에 하는 조회. 답이 없으면 한 번 더 묻고, 그래도 없으면 거절로 끝낸다. 아직 아무것도 보내지 않아 "모르는 결과"가 아니다. 모르는 결과로
   * 두면 돈이 움직이지 않았는데도 수동 확인으로 멈춘다.
   */
  public static <T> T beforeSending(Supplier<T> read) {
    try {
      return read.get();
    } catch (GeneralException first) {
      if (!unknown(first)) {
        throw first;
      }
    }
    try {
      return read.get();
    } catch (GeneralException second) {
      throw unknown(second) ? new GeneralException(MerchantErrorCode.REJECTED, second) : second;
    }
  }

  /** 응답을 받지 못했거나 읽지 못했다. 처리됐는지 모른다. */
  public static MerchantErrorCode noAnswer(RestClientException error) {
    for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
      if (e instanceof SocketTimeoutException || e instanceof HttpTimeoutException) {
        return MerchantErrorCode.TIMEOUT;
      }
    }
    return MerchantErrorCode.UNAVAILABLE;
  }
}
