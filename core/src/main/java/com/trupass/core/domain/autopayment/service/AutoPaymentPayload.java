package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/** 검색하면서 자동 결제를 켤 때 패스키로 서명하는 원문({@link SignedPayload}). */
final class AutoPaymentPayload {
  static final String TYPE = "trupass.auto-payment.v1";

  private AutoPaymentPayload() {}

  static String json(
      String signingRequestId, Long userId, Instant issuedAt, AutoPaymentTerms terms) {
    Map<String, Object> fields = new HashMap<>();
    fields.put("flightSentence", terms.sentences().flight());
    fields.put("staySentence", terms.sentences().stay());
    fields.put("experienceSentence", terms.sentences().experience());
    fields.put("travelerIds", terms.travelerIds());
    // 동의하지 않으면 서명 요청을 만들지 않는다.
    fields.put("personalInfoAgreed", true);
    fields.put("maxAmount", terms.maxAmount());
    fields.put("currency", terms.currency());
    fields.put("waitMinutes", terms.waitMinutes());
    return SignedPayload.json(TYPE, signingRequestId, userId, issuedAt, fields);
  }

  /** 자동 결제의 지금 조건이 서명한 조건 그대로인가. */
  static boolean signedAsIs(AutoPayment payment, AutoPaymentTerms current) {
    String signingRequestId = payment.getSigningRequestId();
    return signingRequestId != null
        && SignedPayload.signedAsIs(
            payment.getSignedPayload(),
            payment.getAssertion(),
            issuedAt -> json(signingRequestId, payment.getUserId(), issuedAt, current));
  }
}
