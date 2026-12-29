package com.trupass.core.domain.autopayment.service;

/** 패스키로 조건에 서명받는 자동 결제의 종류. 한 종류의 서명 요청을 다른 종류에 쓰지 못한다. */
enum SignedKind {
  /** 검색하면서 켜는 자동 결제. */
  AUTO_PAYMENT(
      "aps_", "auto-payment:signing:", "application/vnd.trupass.auto-payment-signature.v1+json"),
  /** 조건부 자동 결제. */
  PRICE_WATCH(
      "pws_", "price-watch:signing:", "application/vnd.trupass.price-watch-signature.v1+json");

  private final String idPrefix;
  private final String redisPrefix;
  private final String auditContentType;

  SignedKind(String idPrefix, String redisPrefix, String auditContentType) {
    this.idPrefix = idPrefix;
    this.redisPrefix = redisPrefix;
    this.auditContentType = auditContentType;
  }

  String idPrefix() {
    return idPrefix;
  }

  String redisPrefix() {
    return redisPrefix;
  }

  String auditContentType() {
    return auditContentType;
  }
}
