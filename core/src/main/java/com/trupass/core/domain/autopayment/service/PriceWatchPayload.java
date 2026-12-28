package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.PriceWatchTerms;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalTime;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 조건부 자동 결제를 걸 때 패스키로 서명하는 원문. challenge는 이 원문(UTF-8)의 SHA-256이라, 조건이 하나라도 다르면 서명이 맞지 않는다.
 *
 * <p>키는 알파벳순이고 공백이 없다. 같은 조건이면 언제나 같은 문자열이 나오므로, 저장한 조건으로 다시 만들어 서명한 원문과 비교할 수 있다. 서명 요청 ID가 무작위라
 * 같은 조건으로 다시 걸어도 예전 서명은 쓸 수 없다.
 */
final class PriceWatchPayload {
  static final String TYPE = "trupass.price-watch.v1";
  static final String SIGNING_REQUEST_PREFIX = "pws_";

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final SecureRandom RANDOM = new SecureRandom();

  private PriceWatchPayload() {}

  static String newSigningRequestId() {
    byte[] bytes = new byte[16];
    RANDOM.nextBytes(bytes);
    return SIGNING_REQUEST_PREFIX + base64Url(bytes);
  }

  static String json(
      String signingRequestId, Long userId, Instant issuedAt, PriceWatchTerms terms) {
    Map<String, Object> fields = new TreeMap<>();
    fields.put("type", TYPE);
    fields.put("signingRequestId", signingRequestId);
    fields.put("userId", userId);
    fields.put("issuedAt", issuedAt.toString());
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
    return MAPPER.writeValueAsString(fields);
  }

  static byte[] challenge(String signedPayload) {
    try {
      return MessageDigest.getInstance("SHA-256")
          .digest(signedPayload.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  /**
   * 예약의 지금 조건이 서명한 조건 그대로인가. 지금 조건으로 만든 원문이 서명한 원문과 같고, 보관한 서명이 그 원문에 한 것인지 본다.
   *
   * <p>서명 값은 걸 때 검증했고 원본이 감사 보관소에 있어 여기서 다시 검증하지 않는다.
   */
  static boolean signedAsIs(PriceWatch watch) {
    String signed = watch.getSignedPayload();
    if (signed == null || watch.getAssertion() == null || watch.getSigningRequestId() == null) {
      return false;
    }
    try {
      Instant issuedAt = Instant.parse(MAPPER.readTree(signed).path("issuedAt").asString());
      return signed.equals(
              json(watch.getSigningRequestId(), watch.getUserId(), issuedAt, watch.getTerms()))
          && base64Url(challenge(signed)).equals(signedChallenge(watch.getAssertion()));
    } catch (JacksonException | DateTimeException | IllegalArgumentException e) {
      return false;
    }
  }

  private static String signedChallenge(String assertion) {
    String clientData =
        MAPPER.readTree(assertion).path("response").path("clientDataJSON").asString();
    return MAPPER.readTree(Base64.getUrlDecoder().decode(clientData)).path("challenge").asString();
  }

  private static String base64Url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
