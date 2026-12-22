package com.trupass.mockmerchant.model;

import java.time.Instant;

/** 견적. {@code offerId}로 hold를 잡을 수 있고, {@code expiresAt}이 지나면 hold를 잡지 못한다(OFFER_NOT_FOUND). */
public record QuoteResponse(
    String offerId,
    String merchantId,
    Category category,
    String title,
    long amount,
    String currency,
    Instant expiresAt) {}
