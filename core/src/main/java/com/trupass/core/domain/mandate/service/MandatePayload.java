package com.trupass.core.domain.mandate.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.json.JsonMapper;

/**
 * 패스키로 서명하는 원문(signedPayload)과 그 challenge.
 *
 * <p>원문은 권한 증명서 내용에 서명 요청 ID · 회원 · 결제수단 · 발급 시각 · 형식 버전을 더한 JSON이다. 무작위 서명 요청 ID와 발급 시각이 들어 있어서 같은
 * 내용으로 다시 요청해도 challenge가 매번 다르다(예전 서명을 다시 쓰지 못한다).
 *
 * <p>정규화: 키는 알파벳순, 공백 없음, 날짜는 {@code yyyy-MM-dd}, 시각은 UTC ISO-8601, 금액은 정수. 같은 값이면 언제나 같은 바이트가 나온다.
 * 서버는 이 원문을 그대로 저장해 두고 검증하므로 FE가 다시 만들 필요는 없다.
 *
 * <p>challenge는 원문 UTF-8 바이트의 SHA-256이다. 서명은 이 challenge에 묶이므로 원문이 한 글자라도 바뀌면 검증에 실패한다.
 */
public record MandatePayload(String signingRequestId, String json, byte[] challenge) {
  static final String TYPE = "trupass.mandate.v1";
  static final String SIGNING_REQUEST_PREFIX = "msr_";

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final SecureRandom RANDOM = new SecureRandom();

  /** 새 서명 요청 ID. {@code msr_} + 난수 16바이트의 base64url(22자). */
  static String newSigningRequestId() {
    byte[] bytes = new byte[16];
    RANDOM.nextBytes(bytes);
    return SIGNING_REQUEST_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static MandatePayload of(
      String signingRequestId,
      Long userId,
      Long paymentMethodId,
      Instant issuedAt,
      MandateDocument document) {
    Map<String, Object> fields = new TreeMap<>();
    fields.put("type", TYPE);
    fields.put("signingRequestId", signingRequestId);
    fields.put("userId", userId);
    fields.put("paymentMethodId", paymentMethodId);
    fields.put("issuedAt", issuedAt.toString());
    fields.put("holderName", document.holderName());
    fields.put("email", document.email());
    fields.put("cardCompany", document.cardCompany());
    fields.put("cardLast4", document.cardLast4());
    fields.put("perPaymentLimit", document.perPaymentLimit());
    fields.put("monthlyLimit", document.monthlyLimit());
    fields.put("allowedItems", document.allowedItems().stream().map(Enum::name).toList());
    fields.put("validFrom", document.validFrom().toString());
    fields.put("validUntil", document.validUntil().toString());
    fields.put("approvalMode", document.approvalMode().name());
    String json = MAPPER.writeValueAsString(fields);
    return new MandatePayload(signingRequestId, json, sha256(json));
  }

  static byte[] sha256(String json) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  public byte[] challenge() {
    return challenge.clone();
  }
}
