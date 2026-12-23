package com.trupass.mockmerchant.model;

import java.time.Instant;

/**
 * 지금 취소하면 돌려줄 금액.
 *
 * @param feeAmount 취소 수수료. {@code refundAmount + feeAmount}가 예약 금액이다.
 * @param freeUntil 이 시각까지는 수수료가 없다.
 */
public record CancellationQuoteResponse(
    String bookingId, long refundAmount, long feeAmount, String currency, Instant freeUntil) {}
