package com.trupass.core.domain.checkout.exception;

import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import org.springframework.http.HttpStatus;

/** 주문 진행 에러. */
public enum CheckoutErrorCode implements BaseErrorCode {
  INVALID_ITEMS(
      HttpStatus.BAD_REQUEST, "CHECKOUT400_1", "주문 항목이 올바르지 않습니다. 판매자마다 한 항목씩, 1~5개를 보내 주세요."),
  /** 고른 여행자 수가 검색한 인원과 다르다. */
  TRAVELER_COUNT_MISMATCH(
      HttpStatus.BAD_REQUEST, "CHECKOUT400_2", "여행자 수가 검색한 인원과 다릅니다. 인원만큼 여행자를 골라 주세요."),
  /** 항공권 예약에는 모든 탑승객의 여권 정보가 필요하다. */
  PASSPORT_REQUIRED(HttpStatus.BAD_REQUEST, "CHECKOUT400_3", "항공권을 예약하려면 모든 여행자의 여권 정보가 필요합니다."),
  /** 해외 여행인데 여행이 끝나는 날 전에 만료되는 여권이 있다. */
  PASSPORT_EXPIRES_DURING_TRIP(
      HttpStatus.BAD_REQUEST,
      "CHECKOUT400_4",
      "여행이 끝나기 전에 만료되는 여권이 있습니다. 여권을 갱신한 뒤 새 여권 정보를 넣어 주세요."),
  CHECKOUT_NOT_FOUND(HttpStatus.NOT_FOUND, "CHECKOUT404_1", "주문을 찾을 수 없습니다."),
  INVALID_STATUS(HttpStatus.CONFLICT, "CHECKOUT409_1", "현재 주문 상태에서 할 수 없는 요청입니다."),
  AMOUNT_MISMATCH(HttpStatus.CONFLICT, "CHECKOUT409_2", "확정된 금액과 요청 금액이 다릅니다."),
  ALREADY_RUNNING(HttpStatus.CONFLICT, "CHECKOUT409_3", "진행 중인 주문이 있습니다. 끝난 뒤 다시 시도해 주세요."),
  /** 판매자 견적의 유효시간이 지나 승인할 수 없다. 주문을 다시 만들어(다시 견적을 받아) 승인한다. */
  QUOTE_EXPIRED(HttpStatus.CONFLICT, "CHECKOUT409_4", "견적 유효시간이 지났습니다. 주문을 다시 만들어 주세요."),
  /** 완료된 주문의 결제가 우리 밖(결제사 화면 등)에서 취소됐다. 응답이 아니라 주문의 실패 코드로 남는다. */
  PAYMENT_CANCELLED_OUTSIDE(HttpStatus.CONFLICT, "CHECKOUT409_6", "결제가 결제사에서 취소돼 운영자가 확인하고 있습니다."),
  /** 초안을 만든 뒤 결제 권한이 바뀌었다(폐기하고 새로 등록). 새 권한으로 주문을 다시 만든다. */
  MANDATE_CHANGED(HttpStatus.CONFLICT, "CHECKOUT409_5", "결제 권한이 바뀌었습니다. 주문을 다시 만들어 주세요."),
  /** 출발일(한국 날짜)이 됐다. 그 뒤로는 항공사 · 숙소가 직접 처리한다. */
  CANCEL_DEADLINE_PASSED(
      HttpStatus.CONFLICT, "CHECKOUT409_7", "출발일부터는 취소할 수 없습니다. 항공사와 숙소에 직접 문의해 주세요."),
  /** 사용자가 확인한 환불 금액보다 지금 돌려받을 금액이 적다. 새 금액을 보여 주고 다시 확인받는다. */
  REFUND_CHANGED(HttpStatus.CONFLICT, "CHECKOUT409_8", "환불 금액이 바뀌었습니다. 새 금액을 확인해 주세요."),
  /** 결제한 결제사가 지금 설정과 달라 환불할 수 없다. */
  REFUND_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "CHECKOUT503_2", "지금은 결제를 환불할 수 없습니다. 잠시 후 다시 시도해 주세요."),
  /** 취소를 끝내지 못했거나 확인한 금액보다 적게 돌려받았다. 응답이 아니라 주문의 실패 코드로 남는다. */
  CANCEL_INCOMPLETE(
      HttpStatus.INTERNAL_SERVER_ERROR, "CHECKOUT500_3", "예약 취소를 끝내지 못해 운영자가 확인하고 있습니다."),
  PAYMENT_CANCEL_UNSUPPORTED(
      HttpStatus.SERVICE_UNAVAILABLE,
      "CHECKOUT503_1",
      "지금 결제사 설정으로는 실패한 주문을 되돌릴 수 없어 주문을 시작할 수 없습니다."),
  NEEDS_MANUAL_REVIEW(
      HttpStatus.INTERNAL_SERVER_ERROR, "CHECKOUT500_1", "자동 되돌리기에 실패해 수동 확인이 필요합니다."),
  /** 주문을 끝내려는데 원장에서 사용자에게서 맡은 돈이 0이 아니다. 응답이 아니라 주문의 실패 코드로 남는다. */
  LEDGER_UNSETTLED(HttpStatus.INTERNAL_SERVER_ERROR, "CHECKOUT500_2", "정산이 맞지 않아 운영자가 확인하고 있습니다.");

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
