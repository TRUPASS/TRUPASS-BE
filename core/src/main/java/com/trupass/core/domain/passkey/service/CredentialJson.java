package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 브라우저가 보낸 PublicKeyCredential(JSON)에서 검증에 쓰는 필드만 골라 새 JSON으로 만든다.
 *
 * <p>요청 본문을 그대로 라이브러리에 넘기지 않는다. 브라우저 · 비밀번호 관리자마다 덧붙이는 필드가 다르고, 모르는 필드나 틀린 타입 하나로 해석이 실패할 수 있다. 필수
 * 필드가 없거나 타입이 다르면 {@code PASSKEY400_2}다.
 *
 * <p>인증 응답의 바이트 필드(id · rawId · clientDataJSON · authenticatorData · signature · userHandle)는
 * base64url인지도 여기서 본다. clientDataJSON은 풀어서 JSON 객체이고 검증 라이브러리가 읽는 type · challenge · origin이 문자열로
 * 있는지까지 본다. 형식이 틀린 요청은 challenge(서명 요청)를 꺼내기 전에 거절해야 한 번뿐인 challenge가 소모되지 않는다. 값이 맞는지(type,
 * challenge, origin 일치)는 여기서 보지 않는다. 그것은 서명 검증 실패다.
 */
final class CredentialJson {
  /** 다시 만든 JSON의 최대 길이. 정상 응답은 수 KB를 넘지 않는다. */
  private static final int MAX_LENGTH = 16_384;

  private static final String PUBLIC_KEY = "public-key";
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Base64.Decoder BASE64URL = Base64.getUrlDecoder();

  private CredentialJson() {}

  /** 등록 응답({@code navigator.credentials.create()}의 결과). */
  static String registration(@Nullable JsonNode credential) {
    ObjectNode rebuilt = base(credential);
    JsonNode response = credential.path("response");
    ObjectNode rebuiltResponse = rebuilt.putObject("response");
    rebuiltResponse.put("clientDataJSON", requiredText(response, "clientDataJSON"));
    rebuiltResponse.put("attestationObject", requiredText(response, "attestationObject"));
    copyTransports(response, rebuiltResponse);
    return write(rebuilt);
  }

  /** 인증 응답({@code navigator.credentials.get()}의 결과). */
  static String assertion(@Nullable JsonNode credential) {
    ObjectNode rebuilt = base(credential);
    requiredBase64Url(credential, "id");
    requiredBase64Url(credential, "rawId");
    JsonNode response = credential.path("response");
    ObjectNode rebuiltResponse = rebuilt.putObject("response");
    String clientDataJson = requiredBase64Url(response, "clientDataJSON");
    requireClientData(clientDataJson);
    rebuiltResponse.put("clientDataJSON", clientDataJson);
    rebuiltResponse.put("authenticatorData", requiredBase64Url(response, "authenticatorData"));
    rebuiltResponse.put("signature", requiredBase64Url(response, "signature"));
    JsonNode userHandle = response.path("userHandle");
    if (userHandle.isString() && !userHandle.stringValue().isEmpty()) {
      rebuiltResponse.put("userHandle", requiredBase64Url(response, "userHandle"));
    }
    return write(rebuilt);
  }

  private static ObjectNode base(@Nullable JsonNode credential) {
    if (credential == null || !credential.isObject() || !credential.path("response").isObject()) {
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }
    if (!PUBLIC_KEY.equals(requiredText(credential, "type"))) {
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }
    ObjectNode rebuilt = MAPPER.createObjectNode();
    rebuilt.put("id", requiredText(credential, "id"));
    rebuilt.put("rawId", requiredText(credential, "rawId"));
    rebuilt.put("type", PUBLIC_KEY);
    JsonNode attachment = credential.path("authenticatorAttachment");
    if (attachment.isString() && !attachment.stringValue().isEmpty()) {
      rebuilt.put("authenticatorAttachment", attachment.stringValue());
    }
    // 확장은 쓰지 않는다. 라이브러리가 이 필드를 요구하므로 빈 객체로 채운다.
    rebuilt.putObject("clientExtensionResults");
    return rebuilt;
  }

  /** 문자열만 든 배열일 때만 옮긴다. 아니면 버린다. */
  private static void copyTransports(JsonNode response, ObjectNode rebuiltResponse) {
    JsonNode transports = response.path("transports");
    if (!transports.isArray()) {
      return;
    }
    ArrayNode copied = MAPPER.createArrayNode();
    for (int i = 0; i < transports.size(); i++) {
      JsonNode transport = transports.get(i);
      if (!transport.isString()) {
        return;
      }
      copied.add(transport.stringValue());
    }
    rebuiltResponse.set("transports", copied);
  }

  private static String requiredText(JsonNode node, String field) {
    JsonNode value = node.path(field);
    if (!value.isString() || value.stringValue().isEmpty()) {
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }
    return value.stringValue();
  }

  private static String requiredBase64Url(JsonNode node, String field) {
    String value = requiredText(node, field);
    try {
      BASE64URL.decode(value);
    } catch (IllegalArgumentException e) {
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }
    return value;
  }

  /** clientDataJSON(base64url)을 풀어 JSON 객체이고 type · challenge(base64url) · origin이 있는지 본다. */
  private static void requireClientData(String clientDataJson) {
    JsonNode clientData;
    try {
      clientData = MAPPER.readTree(BASE64URL.decode(clientDataJson));
    } catch (JacksonException e) {
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }
    if (clientData == null || !clientData.isObject()) {
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }
    requiredText(clientData, "type");
    requiredBase64Url(clientData, "challenge");
    requiredText(clientData, "origin");
  }

  private static String write(ObjectNode rebuilt) {
    String json;
    try {
      json = MAPPER.writeValueAsString(rebuilt);
    } catch (JacksonException e) {
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED, e);
    }
    if (json.length() > MAX_LENGTH) {
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }
    return json;
  }
}
