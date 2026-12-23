package com.trupass.mockmerchant.model;

import java.time.Instant;

/**
 * 확정된 예약.
 *
 * @param refundAmount 취소하며 돌려준 금액. 취소하지 않았으면 null.
 */
public record BookingResponse(
    String bookingId,
    String holdId,
    String merchantId,
    BookingStatus status,
    long amount,
    Long refundAmount,
    String currency,
    Instant updatedAt) {

  public BookingResponse cancelled(long refundAmount, Instant at) {
    return new BookingResponse(
        bookingId, holdId, merchantId, BookingStatus.CANCELLED, amount, refundAmount, currency, at);
  }
}
