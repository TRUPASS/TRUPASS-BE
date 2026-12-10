package com.trupass.core.domain.passkey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;
import com.trupass.core.domain.passkey.client.webauthn4j.Webauthn4jVerifier;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.PasskeyTestProperties;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class CredentialJsonTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void 등록_응답에서_검증에_쓰는_필드만_남긴다() {
    ObjectNode credential = registration();
    credential.put("unknownTopLevel", "x");
    credential.putObject("clientExtensionResults").putObject("credProps").put("rk", true);
    response(credential).put("publicKeyAlgorithm", -7);
    response(credential).put("publicKey", "AAAA");
    response(credential).put("authenticatorData", "AAAA");

    JsonNode rebuilt = JSON.readTree(CredentialJson.registration(credential));

    assertThat(rebuilt.propertyNames())
        .containsExactlyInAnyOrder(
            "id", "rawId", "type", "authenticatorAttachment", "clientExtensionResults", "response");
    assertThat(rebuilt.path("id").asString()).isEqualTo("Y3JlZA");
    assertThat(rebuilt.path("authenticatorAttachment").asString()).isEqualTo("platform");
    assertThat(rebuilt.path("clientExtensionResults").isObject()).isTrue();
    assertThat(rebuilt.path("clientExtensionResults").isEmpty()).isTrue();
    assertThat(rebuilt.path("response").propertyNames())
        .containsExactlyInAnyOrder("clientDataJSON", "attestationObject", "transports");
    assertThat(rebuilt.path("response").path("transports").toString())
        .isEqualTo("[\"internal\",\"hybrid\"]");
  }

  @Test
  void 인증_응답에서_검증에_쓰는_필드만_남긴다() {
    ObjectNode credential = assertion();
    credential.put("unknownTopLevel", 1);
    credential.putObject("clientExtensionResults").put("appid", true);
    response(credential).put("attestationObject", "AAAA");

    JsonNode rebuilt = JSON.readTree(CredentialJson.assertion(credential));

    assertThat(rebuilt.propertyNames())
        .containsExactlyInAnyOrder("id", "rawId", "type", "clientExtensionResults", "response");
    assertThat(rebuilt.path("clientExtensionResults").isEmpty()).isTrue();
    assertThat(rebuilt.path("response").propertyNames())
        .containsExactlyInAnyOrder(
            "clientDataJSON", "authenticatorData", "signature", "userHandle");
  }

  @Test
  void 모르는_필드가_섞인_실제_응답도_추린_뒤에는_검증을_통과한다() {
    Webauthn4jVerifier verifier =
        new Webauthn4jVerifier(
            PasskeyRelyingParty.resolve(
                PasskeyTestProperties.passkey(), List.of(PasskeyTestAuthenticator.ORIGIN)));
    PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();
    Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    SecureRandom random = new SecureRandom();

    // 등록: 브라우저와 확장 프로그램이 덧붙이는 필드를 섞는다
    byte[] registrationChallenge = new byte[32];
    random.nextBytes(registrationChallenge);
    ObjectNode creation = JSON.createObjectNode();
    creation.putObject("rp").put("id", PasskeyTestAuthenticator.RP_ID).put("name", "Trupass");
    creation
        .putObject("user")
        .put("id", "dXNlci1oYW5kbGU")
        .put("name", "traveler@example.com")
        .put("displayName", "여행자");
    creation.put("challenge", encoder.encodeToString(registrationChallenge));
    creation.putArray("pubKeyCredParams").addObject().put("type", "public-key").put("alg", -7);
    creation.putArray("excludeCredentials");
    creation.putObject("authenticatorSelection").put("userVerification", "required");
    creation.put("attestation", "none");
    ObjectNode registration = (ObjectNode) JSON.readTree(device.register(creation.toString()));
    registration.put("unknownTopLevel", "x");
    registration.putObject("clientExtensionResults").putObject("credProps").put("rk", true);
    response(registration).put("publicKeyAlgorithm", -7);
    response(registration).put("publicKey", "AAAA");
    response(registration).put("authenticatorData", "AAAA");
    response(registration).putObject("injected").put("deep", true);

    WebAuthnClientDTO.RegisteredCredential registered =
        verifier.verifyRegistration(
            CredentialJson.registration(registration), registrationChallenge);

    assertThat(registered.credentialId()).isEqualTo(registration.path("id").asString());

    // 인증
    byte[] assertionChallenge = new byte[32];
    random.nextBytes(assertionChallenge);
    ObjectNode request = JSON.createObjectNode();
    request.put("challenge", encoder.encodeToString(assertionChallenge));
    request.put("rpId", PasskeyTestAuthenticator.RP_ID);
    request
        .putArray("allowCredentials")
        .addObject()
        .put("type", "public-key")
        .put("id", registered.credentialId());
    request.put("userVerification", "required");
    ObjectNode assertion = (ObjectNode) JSON.readTree(device.assertWith(request.toString()));
    assertion.put("unknownTopLevel", 1);
    assertion.put("authenticatorAttachment", "platform");
    assertion.putObject("clientExtensionResults").put("appid", true);
    response(assertion).put("attestationObject", "AAAA");
    response(assertion).putArray("transports").add("internal");

    WebAuthnClientDTO.AssertionResult result =
        verifier.verifyAssertion(
            CredentialJson.assertion(assertion),
            assertionChallenge,
            new WebAuthnClientDTO.StoredCredential(
                registered.attestedCredentialData(),
                registered.signCount(),
                registered.uvInitialized(),
                registered.backupEligible(),
                registered.backedUp(),
                registered.transports()));

    assertThat(result.signCount()).isGreaterThanOrEqualTo(registered.signCount());
  }

  @Test
  void 문자열이_아닌_transports와_선택_필드는_버리고_통과시킨다() {
    ObjectNode credential = registration();
    response(credential).putArray("transports").add("internal").add(1);
    credential.put("authenticatorAttachment", 3);
    assertThat(
            JSON.readTree(CredentialJson.registration(credential))
                .path("response")
                .has("transports"))
        .isFalse();
    assertThat(
            JSON.readTree(CredentialJson.registration(credential)).has("authenticatorAttachment"))
        .isFalse();

    response(credential).put("transports", "internal");
    assertThat(
            JSON.readTree(CredentialJson.registration(credential))
                .path("response")
                .has("transports"))
        .isFalse();

    ObjectNode assertion = assertion();
    response(assertion).put("userHandle", 1);
    assertThat(
            JSON.readTree(CredentialJson.assertion(assertion)).path("response").has("userHandle"))
        .isFalse();
    response(assertion).putNull("userHandle");
    assertThat(
            JSON.readTree(CredentialJson.assertion(assertion)).path("response").has("userHandle"))
        .isFalse();
  }

  @Test
  void 객체가_아니거나_response가_객체가_아니면_검증_실패다() {
    assertRejected(() -> CredentialJson.registration(null));
    assertRejected(() -> CredentialJson.assertion(null));
    for (String json : new String[] {"[]", "\"text\"", "1", "null", "{}", "{\"response\":1}"}) {
      assertRejected(() -> CredentialJson.registration(JSON.readTree(json)));
      assertRejected(() -> CredentialJson.assertion(JSON.readTree(json)));
    }
  }

  @Test
  void 필수_필드가_없거나_문자열이_아니면_검증_실패다() {
    for (String field : new String[] {"id", "rawId", "type"}) {
      assertRejected(
          () -> CredentialJson.registration(mutate(registration(), c -> c.remove(field))));
      assertRejected(
          () -> CredentialJson.registration(mutate(registration(), c -> c.put(field, 1))));
      assertRejected(
          () -> CredentialJson.registration(mutate(registration(), c -> c.put(field, ""))));
      assertRejected(() -> CredentialJson.assertion(mutate(assertion(), c -> c.remove(field))));
    }
    for (String field : new String[] {"clientDataJSON", "attestationObject"}) {
      assertRejected(() ->
          CredentialJson.registration(mutate(registration(), c -> response(c).remove(field))));
      assertRejected(() ->
          CredentialJson.registration(mutate(registration(), c -> response(c).put(field, 1))));
    }
    for (String field : new String[] {"clientDataJSON", "authenticatorData", "signature"}) {
      assertRejected(
          () -> CredentialJson.assertion(mutate(assertion(), c -> response(c).remove(field))));
      assertRejected(
          () -> CredentialJson.assertion(mutate(assertion(), c -> response(c).putArray(field))));
    }
  }

  @Test
  void 인증_응답의_바이트_필드가_base64url이_아니면_검증_실패다() {
    // 표준 base64 문자(+ /), 그 밖의 문자, 길이가 맞지 않는 값
    for (String bad : new String[] {"ab+c", "ab/c", "e30!", "e30 ", "A"}) {
      for (String field : new String[] {"id", "rawId"}) {
        assertRejected(() -> CredentialJson.assertion(mutate(assertion(), c -> c.put(field, bad))));
      }
      for (String field :
          new String[] {"clientDataJSON", "authenticatorData", "signature", "userHandle"}) {
        assertRejected(
            () -> CredentialJson.assertion(mutate(assertion(), c -> response(c).put(field, bad))));
      }
    }
  }

  @Test
  void 인증_응답의_clientDataJSON이_JSON_객체가_아니거나_필수_필드가_없으면_검증_실패다() {
    for (String json :
        new String[] {
          "{", // base64url 로는 맞지만("ew") JSON 이 아니다
          "[]",
          "\"text\"",
          "{\"challenge\":\"AQID\",\"origin\":\"http://localhost:5173\"}",
          "{\"type\":\"webauthn.get\",\"origin\":\"http://localhost:5173\"}",
          "{\"type\":\"webauthn.get\",\"challenge\":\"AQID\"}",
          "{\"type\":1,\"challenge\":\"AQID\",\"origin\":\"http://localhost:5173\"}",
          "{\"type\":\"webauthn.get\",\"challenge\":\"a+b/\",\"origin\":\"http://localhost:5173\"}"
        }) {
      assertRejected(() ->
          CredentialJson.assertion(
              mutate(assertion(), c -> response(c).put("clientDataJSON", clientData(json)))));
    }
    assertThat(clientData("{")).isEqualTo("ew");
  }

  @Test
  void type이_public_key가_아니면_검증_실패다() {
    assertRejected(
        () -> CredentialJson.registration(mutate(registration(), c -> c.put("type", "password"))));
    assertRejected(
        () -> CredentialJson.assertion(mutate(assertion(), c -> c.put("type", "PUBLIC-KEY"))));
  }

  @Test
  void 다시_만든_JSON이_16384자를_넘으면_검증_실패다() {
    // 뼈대(필드 이름 · 따옴표)를 뺀 값의 길이만 조절해 경계 바로 아래와 위를 만든다.
    int skeleton = CredentialJson.registration(mutate(registration(), c -> fill(c, 0))).length();
    int room = 16_384 - skeleton;

    assertThat(CredentialJson.registration(mutate(registration(), c -> fill(c, room))))
        .hasSize(16_384);
    assertRejected(
        () -> CredentialJson.registration(mutate(registration(), c -> fill(c, room + 1))));
    assertRejected(() ->
        CredentialJson.assertion(
            mutate(assertion(), c -> response(c).put("signature", "A".repeat(20_000)))));
  }

  /** attestationObject 를 {@code "A" + length 글자}로 바꾼다(빈 문자열은 필수 필드 검사에 걸린다). */
  private static void fill(ObjectNode credential, int length) {
    response(credential).put("attestationObject", "A" + "A".repeat(length));
  }

  /** 형식이 맞는 clientDataJSON(값은 검증하지 않는다). */
  private static final String CLIENT_DATA =
      clientData(
          "{\"type\":\"webauthn.get\",\"challenge\":\"AQID\",\"origin\":\"http://localhost:5173\"}");

  private static String clientData(String json) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(json.getBytes(StandardCharsets.UTF_8));
  }

  private static ObjectNode registration() {
    ObjectNode credential = JSON.createObjectNode();
    credential.put("id", "Y3JlZA");
    credential.put("rawId", "Y3JlZA");
    credential.put("type", "public-key");
    credential.put("authenticatorAttachment", "platform");
    ObjectNode response = credential.putObject("response");
    response.put("clientDataJSON", "e30");
    response.put("attestationObject", "AAAA");
    response.putArray("transports").add("internal").add("hybrid");
    return credential;
  }

  private static ObjectNode assertion() {
    ObjectNode credential = JSON.createObjectNode();
    credential.put("id", "Y3JlZA");
    credential.put("rawId", "Y3JlZA");
    credential.put("type", "public-key");
    ObjectNode response = credential.putObject("response");
    response.put("clientDataJSON", CLIENT_DATA);
    response.put("authenticatorData", "AAAA");
    response.put("signature", "AAAA");
    response.put("userHandle", "aGFuZGxl");
    return credential;
  }

  private static ObjectNode mutate(ObjectNode credential, Consumer<ObjectNode> change) {
    change.accept(credential);
    return credential;
  }

  private static ObjectNode response(ObjectNode credential) {
    return (ObjectNode) credential.get("response");
  }

  private static void assertRejected(ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PasskeyErrorCode.VERIFICATION_FAILED);
  }
}
