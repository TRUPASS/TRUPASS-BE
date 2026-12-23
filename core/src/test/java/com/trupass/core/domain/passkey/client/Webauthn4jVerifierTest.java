package com.trupass.core.domain.passkey.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;
import com.trupass.core.domain.passkey.client.webauthn4j.Webauthn4jVerifier;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.global.config.TrupassProperties;
import com.trupass.core.support.PasskeyTestAuthenticator;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 실제 webauthn4j로 검증 규칙을 확인한다. 브라우저와 인증기는 {@link PasskeyTestAuthenticator}(소프트웨어 인증기)가 대신한다.
 *
 * <p>Boot BOM을 올려 Jackson 버전이 바뀌면 이 테스트로 라이브러리가 그대로 도는지 다시 본다.
 */
class Webauthn4jVerifierTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final String USER_HANDLE = ENCODER.encodeToString(random(32));

  private final Webauthn4jVerifier verifier =
      new Webauthn4jVerifier(
          PasskeyRelyingParty.resolve(
              new TrupassProperties.Passkey(
                  PasskeyTestAuthenticator.RP_ID,
                  "Trupass",
                  List.of(PasskeyTestAuthenticator.ORIGIN),
                  Duration.ofMinutes(5),
                  Duration.ofMinutes(5),
                  Duration.ofMinutes(10),
                  Duration.ofMinutes(5),
                  Duration.ofHours(72),
                  10,
                  new TrupassProperties.PasskeyReset(
                      Duration.ofHours(72), Duration.ofDays(7), true)),
              List.of(PasskeyTestAuthenticator.ORIGIN)));

  private final PasskeyTestAuthenticator device = new PasskeyTestAuthenticator();

  @Test
  void 등록_응답을_검증하고_저장할_값을_돌려준다() {
    byte[] challenge = random(32);
    String credential = device.register(creationOptions(challenge, PasskeyTestAuthenticator.RP_ID));

    WebAuthnClientDTO.RegisteredCredential registered =
        verifier.verifyRegistration(credential, challenge);

    assertThat(registered.credentialId())
        .isEqualTo(PasskeyTestAuthenticator.credentialIdOf(credential));
    assertThat(registered.attestedCredentialData()).isNotBlank();
    assertThat(registered.uvInitialized()).isTrue();
    assertThat(registered.signCount()).isNotNegative();
    assertThat(registered.transports()).isNotNull();
  }

  @Test
  void 다른_origin에서_만든_등록_응답은_거절한다() {
    byte[] challenge = random(32);
    String credential =
        device
            .withOrigin("https://evil.example.com")
            .register(creationOptions(challenge, PasskeyTestAuthenticator.RP_ID));

    assertRejected(() -> verifier.verifyRegistration(credential, challenge));
  }

  @Test
  void 다른_RP_ID로_만든_등록_응답은_거절한다() {
    byte[] challenge = random(32);
    String credential = device.register(creationOptions(challenge, "example.com"));

    assertRejected(() -> verifier.verifyRegistration(credential, challenge));
  }

  @Test
  void challenge가_다르면_등록_응답을_거절한다() {
    String credential =
        device.register(creationOptions(random(32), PasskeyTestAuthenticator.RP_ID));

    assertRejected(() -> verifier.verifyRegistration(credential, random(32)));
  }

  @Test
  void 사용자_확인이_없는_응답은_거절한다() {
    byte[] registrationChallenge = random(32);
    String withoutUv =
        device
            .withoutUserVerification()
            .register(creationOptions(registrationChallenge, PasskeyTestAuthenticator.RP_ID));
    assertRejected(() -> verifier.verifyRegistration(withoutUv, registrationChallenge));

    Registered registered = register(device);
    byte[] challenge = random(32);
    String assertion =
        device.withoutUserVerification().assertWith(requestOptions(challenge, registered));
    assertRejected(() -> verifier.verifyAssertion(assertion, challenge, registered.stored()));
  }

  @Test
  void 인증_응답을_검증하면_서명_횟수가_늘어난다() {
    Registered registered = register(device);
    byte[] challenge = random(32);
    String assertion = device.assertWith(requestOptions(challenge, registered));

    assertThat(verifier.credentialIdOf(assertion)).isEqualTo(registered.credentialId());
    WebAuthnClientDTO.AssertionResult result =
        verifier.verifyAssertion(assertion, challenge, registered.stored());

    assertThat(result.signCount()).isGreaterThan(registered.stored().signCount());
  }

  @Test
  void 인증_응답의_challenge나_origin이_다르면_거절한다() {
    Registered registered = register(device);
    byte[] challenge = random(32);

    String assertion = device.assertWith(requestOptions(challenge, registered));
    assertRejected(() -> verifier.verifyAssertion(assertion, random(32), registered.stored()));

    String phished =
        device
            .withOrigin("https://evil.example.com")
            .assertWith(requestOptions(challenge, registered));
    assertRejected(() -> verifier.verifyAssertion(phished, challenge, registered.stored()));
  }

  @Test
  void 서명_횟수가_저장된_값보다_작으면_거절한다() {
    Registered registered = register(device);
    byte[] challenge = random(32);
    String assertion = device.assertWith(requestOptions(challenge, registered));
    WebAuthnClientDTO.StoredCredential ahead =
        new WebAuthnClientDTO.StoredCredential(
            registered.stored().attestedCredentialData(), 1_000_000, true, false, false, List.of());

    assertRejected(() -> verifier.verifyAssertion(assertion, challenge, ahead));
  }

  @Test
  void 다른_패스키의_서명은_거절한다() {
    Registered mine = register(device);
    PasskeyTestAuthenticator otherDevice = new PasskeyTestAuthenticator();
    Registered others = register(otherDevice);
    byte[] challenge = random(32);
    String assertion = otherDevice.assertWith(requestOptions(challenge, others));

    assertRejected(() -> verifier.verifyAssertion(assertion, challenge, mine.stored()));
  }

  @Test
  void 깨진_등록_응답은_모두_검증_실패다() {
    byte[] challenge = random(32);
    String valid = device.register(creationOptions(challenge, PasskeyTestAuthenticator.RP_ID));
    List<String> broken =
        List.of(
            "{\"id\":",
            "{}",
            "[]",
            "\"text\"",
            mutate(valid, credential -> credential.remove("response")),
            mutate(valid, credential -> credential.put("response", 1)),
            mutate(valid, credential -> response(credential).put("clientDataJSON", "@@@")),
            mutate(valid, credential -> response(credential).put("attestationObject", "@@@")),
            mutate(valid, credential -> response(credential).putArray("transports").add(1)));

    for (String input : broken) {
      assertRejected(() -> verifier.verifyRegistration(input, challenge));
    }
  }

  @Test
  void 깨진_인증_응답은_모두_검증_실패다() {
    Registered registered = register(device);
    byte[] challenge = random(32);
    String valid = device.assertWith(requestOptions(challenge, registered));
    List<String> broken =
        List.of(
            "{\"id\":",
            "{}",
            "[]",
            "\"text\"",
            mutate(valid, credential -> credential.remove("response")),
            mutate(valid, credential -> credential.put("response", 1)),
            mutate(valid, credential -> response(credential).put("clientDataJSON", "@@@")),
            mutate(valid, credential -> response(credential).put("signature", "@@@")));

    for (String input : broken) {
      assertRejected(() -> verifier.verifyAssertion(input, challenge, registered.stored()));
    }
  }

  @Test
  void 깨진_응답에서는_credential_id를_읽지_않는다() {
    for (String input : List.of("{\"id\":", "{}", "[]", "\"text\"", "{\"response\":1}")) {
      assertRejected(() -> verifier.credentialIdOf(input));
    }
  }

  @Test
  void 저장된_공개키_데이터가_깨졌으면_요청_오류가_아니라_서버_오류다() {
    Registered registered = register(device);
    byte[] challenge = random(32);
    String assertion = device.assertWith(requestOptions(challenge, registered));

    for (String corrupted : List.of("@@@", "AAAA", "")) {
      WebAuthnClientDTO.StoredCredential stored =
          new WebAuthnClientDTO.StoredCredential(corrupted, 0, true, false, false, List.of());
      assertThatThrownBy(() -> verifier.verifyAssertion(assertion, challenge, stored))
          .as("attestedCredentialData=%s", corrupted)
          .isInstanceOf(IllegalStateException.class);
    }
  }

  private Registered register(PasskeyTestAuthenticator authenticator) {
    byte[] challenge = random(32);
    WebAuthnClientDTO.RegisteredCredential registered =
        verifier.verifyRegistration(
            authenticator.register(creationOptions(challenge, PasskeyTestAuthenticator.RP_ID)),
            challenge);
    return new Registered(
        registered.credentialId(),
        new WebAuthnClientDTO.StoredCredential(
            registered.attestedCredentialData(),
            registered.signCount(),
            registered.uvInitialized(),
            registered.backupEligible(),
            registered.backedUp(),
            registered.transports()));
  }

  private record Registered(String credentialId, WebAuthnClientDTO.StoredCredential stored) {}

  private static String creationOptions(byte[] challenge, String rpId) {
    ObjectNode options = JSON.createObjectNode();
    options.putObject("rp").put("id", rpId).put("name", "Trupass");
    options
        .putObject("user")
        .put("id", USER_HANDLE)
        .put("name", "traveler@example.com")
        .put("displayName", "여행자");
    options.put("challenge", ENCODER.encodeToString(challenge));
    options.putArray("pubKeyCredParams").addObject().put("type", "public-key").put("alg", -7);
    options.put("timeout", 60_000);
    options.putArray("excludeCredentials");
    options
        .putObject("authenticatorSelection")
        .put("residentKey", "preferred")
        .put("requireResidentKey", false)
        .put("userVerification", "required");
    options.put("attestation", "none");
    return options.toString();
  }

  private static String requestOptions(byte[] challenge, Registered registered) {
    ObjectNode options = JSON.createObjectNode();
    options.put("challenge", ENCODER.encodeToString(challenge));
    options.put("timeout", 60_000);
    options.put("rpId", PasskeyTestAuthenticator.RP_ID);
    options
        .putArray("allowCredentials")
        .addObject()
        .put("type", "public-key")
        .put("id", registered.credentialId());
    options.put("userVerification", "required");
    return options.toString();
  }

  private static String mutate(String credentialJson, Consumer<ObjectNode> change) {
    ObjectNode credential = (ObjectNode) JSON.readTree(credentialJson);
    change.accept(credential);
    return credential.toString();
  }

  private static ObjectNode response(ObjectNode credential) {
    return (ObjectNode) credential.get("response");
  }

  private static byte[] random(int length) {
    byte[] bytes = new byte[length];
    RANDOM.nextBytes(bytes);
    return bytes;
  }

  private static void assertRejected(ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PasskeyErrorCode.VERIFICATION_FAILED);
  }
}
