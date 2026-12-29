package com.trupass.core.domain.autopayment.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 자동 결제의 조건에 패스키로 서명하는 원문. challenge는 이 원문(UTF-8)의 SHA-256이라, 조건이 하나라도 다르면 서명이 맞지 않는다.
 *
 * <p>키는 알파벳순이고 공백이 없다. 같은 조건이면 언제나 같은 문자열이 나오므로, 저장한 조건으로 다시 만들어 서명한 원문과 비교할 수 있다. 서명 요청 ID가 무작위라
 * 같은 조건으로 다시 켜도 예전 서명은 쓸 수 없다.
 */
final class SignedPayload {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private SignedPayload() {}

  /** 조건에 종류 · 서명 요청 ID · 회원 · 발급 시각을 더한 원문. */
  static String json(
      String type,
      String signingRequestId,
      Long userId,
      Instant issuedAt,
      Map<String, Object> terms) {
    Map<String, Object> fields = new TreeMap<>(terms);
    fields.put("type", type);
    fields.put("signingRequestId", signingRequestId);
    fields.put("userId", userId);
    fields.put("issuedAt", issuedAt.toString());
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
   * 지금 조건으로 만든 원문이 서명한 원문과 같고, 보관한 서명이 그 원문에 한 것인가. 서명한 기록이 없으면 false다.
   *
   * <p>서명 값은 켤 때 검증했고 원본이 감사 보관소에 있어 여기서 다시 검증하지 않는다.
   *
   * @param current 발급 시각을 받아 지금 조건으로 원문을 만든다
   */
  static boolean signedAsIs(
      @Nullable String signed, @Nullable String assertion, Function<Instant, String> current) {
    if (signed == null || assertion == null) {
      return false;
    }
    try {
      Instant issuedAt = Instant.parse(MAPPER.readTree(signed).path("issuedAt").asString());
      return signed.equals(current.apply(issuedAt))
          && base64Url(challenge(signed)).equals(signedChallenge(assertion));
    } catch (JacksonException | DateTimeException | IllegalArgumentException e) {
      return false;
    }
  }

  private static String signedChallenge(String assertion) {
    String clientData =
        MAPPER.readTree(assertion).path("response").path("clientDataJSON").asString();
    return MAPPER.readTree(Base64.getUrlDecoder().decode(clientData)).path("challenge").asString();
  }

  static String base64Url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
