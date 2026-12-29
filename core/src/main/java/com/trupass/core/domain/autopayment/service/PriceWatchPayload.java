package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.PriceWatchTerms;
import java.time.Instant;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;

/** 조건부 자동 결제를 걸 때 패스키로 서명하는 원문({@link SignedPayload}). */
final class PriceWatchPayload {
  static final String TYPE = "trupass.price-watch.v1";

  private PriceWatchPayload() {}

  static String json(
      String signingRequestId, Long userId, Instant issuedAt, PriceWatchTerms terms) {
    Map<String, Object> fields = new HashMap<>();
    fields.put("searchId", terms.searchId());
    fields.put("versionNo", terms.versionNo());
    fields.put("destination", terms.destination());
    fields.put("departureDate", terms.departureDate().toString());
    fields.put("returnDate", terms.returnDate().toString());
    fields.put("targetAmount", terms.targetAmount());
    fields.put("currency", terms.currency());
    fields.put("deadline", terms.deadline().toString());
    fields.put("travelerIds", terms.travelerIds());
    // 동의하지 않으면 서명 요청을 만들지 않는다.
    fields.put("personalInfoAgreed", true);
    fields.put("intervalHours", terms.schedule().intervalHours());
    fields.put("checkTimes", terms.schedule().times().stream().map(LocalTime::toString).toList());
    fields.put("timeZone", "Asia/Seoul");
    fields.put("waitMinutes", terms.waitMinutes());
    fields.put("nightPaymentAgreed", terms.nightPaymentAgreed());
    return SignedPayload.json(TYPE, signingRequestId, userId, issuedAt, fields);
  }

  /** 예약의 지금 조건이 서명한 조건 그대로인가. */
  static boolean signedAsIs(PriceWatch watch) {
    String signingRequestId = watch.getSigningRequestId();
    return signingRequestId != null
        && SignedPayload.signedAsIs(
            watch.getSignedPayload(),
            watch.getAssertion(),
            issuedAt -> json(signingRequestId, watch.getUserId(), issuedAt, watch.getTerms()));
  }
}
