package com.trupass.core.support;

import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.data.AttestationConveyancePreference;
import com.webauthn4j.data.AuthenticatorSelectionCriteria;
import com.webauthn4j.data.PublicKeyCredentialCreationOptions;
import com.webauthn4j.data.PublicKeyCredentialDescriptor;
import com.webauthn4j.data.PublicKeyCredentialParameters;
import com.webauthn4j.data.PublicKeyCredentialRequestOptions;
import com.webauthn4j.data.PublicKeyCredentialRpEntity;
import com.webauthn4j.data.PublicKeyCredentialType;
import com.webauthn4j.data.PublicKeyCredentialUserEntity;
import com.webauthn4j.data.ResidentKeyRequirement;
import com.webauthn4j.data.UserVerificationRequirement;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.client.Origin;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.test.authenticator.webauthn.NoneAttestationAuthenticator;
import com.webauthn4j.test.authenticator.webauthn.WebAuthnAuthenticatorAdaptor;
import com.webauthn4j.test.client.ClientPlatform;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 브라우저와 인증기 노릇을 하는 테스트용 가짜. 서버가 준 옵션 JSON을 받아 {@code navigator.credentials.create()} · {@code
 * get()}이 돌려주는 것과 같은 모양의 credential JSON을 만든다(webauthn4j-test의 소프트웨어 인증기).
 *
 * <p>인스턴스 하나가 기기 하나다. 등록한 패스키의 개인키를 그 인스턴스가 들고 있고, 다른 인스턴스는 그 패스키로 서명하지 못한다. {@link #withOrigin} ·
 * {@link #withoutUserVerification}으로 만든 변형은 같은 기기(같은 키)를 쓰면서 브라우저 쪽 조건만 바꾼다.
 *
 * <p>옵션 JSON은 {@code publicKey} 객체여도 되고, 서버 응답 본문({@code {"result":{"publicKey":{...}}}})을 통째로 넘겨도
 * 된다.
 */
public final class PasskeyTestAuthenticator {
  /** local 기본 설정({@code trupass.passkey.allowed-origins})의 origin. */
  public static final String ORIGIN = "http://localhost:5173";

  /** local 기본 설정({@code trupass.passkey.rp-id})의 RP ID. */
  public static final String RP_ID = "localhost";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

  private final ObjectConverter objectConverter;
  private final WebAuthnAuthenticatorAdaptor authenticator;
  private final String origin;
  private final boolean userVerification;

  /** 새 기기. origin은 {@link #ORIGIN}이고 사용자 확인(UV)을 한다. */
  public PasskeyTestAuthenticator() {
    this(
        new ObjectConverter(),
        new WebAuthnAuthenticatorAdaptor(new NoneAttestationAuthenticator()),
        ORIGIN,
        true);
  }

  private PasskeyTestAuthenticator(
      ObjectConverter objectConverter,
      WebAuthnAuthenticatorAdaptor authenticator,
      String origin,
      boolean userVerification) {
    this.objectConverter = objectConverter;
    this.authenticator = authenticator;
    this.origin = origin;
    this.userVerification = userVerification;
  }

  /** 같은 기기를 다른 origin의 페이지에서 쓴다(피싱 사이트 재현). */
  public PasskeyTestAuthenticator withOrigin(String otherOrigin) {
    return new PasskeyTestAuthenticator(
        objectConverter, authenticator, otherOrigin, userVerification);
  }

  /** 같은 기기가 사용자 확인(생체 · PIN) 없이 응답한다. 서버 옵션의 {@code userVerification}은 무시한다. */
  public PasskeyTestAuthenticator withoutUserVerification() {
    return new PasskeyTestAuthenticator(objectConverter, authenticator, origin, false);
  }

  /**
   * 패스키를 만든다.
   *
   * @param creationOptionsJson {@code POST /passkeys/registration/options}의 {@code publicKey}
   * @return {@code POST /passkeys/registration/verify}의 {@code credential}에 넣을 JSON
   */
  public String register(String creationOptionsJson) {
    JsonNode options = publicKey(creationOptionsJson);
    JsonNode rp = options.path("rp");
    JsonNode user = options.path("user");
    List<PublicKeyCredentialParameters> parameters = new ArrayList<>();
    for (JsonNode parameter : options.path("pubKeyCredParams")) {
      parameters.add(
          new PublicKeyCredentialParameters(
              PublicKeyCredentialType.create(parameter.path("type").asString()),
              COSEAlgorithmIdentifier.create(parameter.path("alg").asLong())));
    }
    PublicKeyCredentialCreationOptions creationOptions =
        new PublicKeyCredentialCreationOptions(
            new PublicKeyCredentialRpEntity(rp.path("id").asString(), rp.path("name").asString()),
            new PublicKeyCredentialUserEntity(
                DECODER.decode(user.path("id").asString()),
                user.path("name").asString(),
                user.path("displayName").asString()),
            new DefaultChallenge(DECODER.decode(options.path("challenge").asString())),
            parameters,
            options.path("timeout").asLong(),
            descriptors(options.path("excludeCredentials")),
            new AuthenticatorSelectionCriteria(
                null,
                ResidentKeyRequirement.PREFERRED,
                userVerification(options.path("authenticatorSelection").path("userVerification"))),
            AttestationConveyancePreference.NONE,
            null);
    String credential =
        objectConverter.getJsonMapper().writeValueAsString(client().create(creationOptions));
    return userVerification ? credential : withoutUvFlag(credential, rp.path("id").asString());
  }

  /**
   * 등록 응답의 인증기 데이터에서 사용자 확인(UV) 비트를 끈다. 소프트웨어 인증기는 등록할 때 늘 사용자 확인을 한 것으로 답하는데, attestation이 {@code
   * none}이면 인증기 데이터에 서명이 없어서 비트만 꺼도 사용자 확인을 하지 않는 인증기가 만든 응답과 같아진다.
   */
  private static String withoutUvFlag(String credentialJson, String rpId) {
    ObjectNode credential = (ObjectNode) JSON.readTree(credentialJson);
    ObjectNode response = (ObjectNode) credential.get("response");
    byte[] attestationObject = DECODER.decode(response.path("attestationObject").asString());
    byte[] rpIdHash = sha256(rpId.getBytes(StandardCharsets.UTF_8));
    int flags = indexOf(attestationObject, rpIdHash) + rpIdHash.length;
    attestationObject[flags] &= (byte) ~0x04;
    response.put("attestationObject", ENCODER.encodeToString(attestationObject));
    return credential.toString();
  }

  private static int indexOf(byte[] bytes, byte[] part) {
    for (int i = 0; i + part.length < bytes.length; i++) {
      if (Arrays.equals(bytes, i, i + part.length, part, 0, part.length)) {
        return i;
      }
    }
    throw new IllegalStateException("attestationObject에서 RP ID 해시를 찾지 못했다");
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * 이 기기에 있는 패스키로 서명한다. {@code allowCredentials} 가운데 이 기기가 가진 패스키를 쓴다.
   *
   * @param requestOptionsJson {@code POST /step-up/options}의 {@code publicKey}
   * @return {@code POST /step-up/verify}의 {@code credential}에 넣을 JSON
   */
  public String assertWith(String requestOptionsJson) {
    JsonNode options = publicKey(requestOptionsJson);
    return assertWith(options, descriptors(options.path("allowCredentials")));
  }

  /**
   * 서버가 준 {@code allowCredentials}를 무시하고 이 credential로 서명한다. 서버가 목록에서 뺀 패스키로 응답을 만들어 보내는 경우를 재현한다.
   *
   * @param credentialId 서명할 패스키의 credential id(base64url)
   */
  public String assertWith(String requestOptionsJson, String credentialId) {
    return assertWith(
        publicKey(requestOptionsJson),
        List.of(
            new PublicKeyCredentialDescriptor(
                PublicKeyCredentialType.PUBLIC_KEY, DECODER.decode(credentialId), null)));
  }

  /**
   * 예전에 만든 등록 응답을 새 challenge에 다시 쓴다. attestation이 {@code none}이면 {@code attestationObject}가
   * challenge에 묶이지 않아서, {@code clientDataJSON}만 새로 만들면 같은 credential을 다시 등록하는 요청이 된다.
   *
   * @param earlierCredentialJson {@link #register}가 예전에 돌려준 JSON
   * @param creationOptionsJson 새로 받은 등록 옵션
   */
  public String replayRegistration(String earlierCredentialJson, String creationOptionsJson) {
    String challenge = publicKey(creationOptionsJson).path("challenge").asString();
    ObjectNode clientData = JSON.createObjectNode();
    clientData.put("type", "webauthn.create");
    clientData.put("challenge", challenge);
    clientData.put("origin", origin);
    clientData.put("crossOrigin", false);
    ObjectNode credential = (ObjectNode) JSON.readTree(earlierCredentialJson);
    ((ObjectNode) credential.get("response"))
        .put(
            "clientDataJSON",
            ENCODER.encodeToString(clientData.toString().getBytes(StandardCharsets.UTF_8)));
    return credential.toString();
  }

  /** credential JSON의 credential id(base64url). */
  public static String credentialIdOf(String credentialJson) {
    return JSON.readTree(credentialJson).path("id").asString();
  }

  private String assertWith(JsonNode options, List<PublicKeyCredentialDescriptor> allowed) {
    PublicKeyCredentialRequestOptions requestOptions =
        new PublicKeyCredentialRequestOptions(
            new DefaultChallenge(DECODER.decode(options.path("challenge").asString())),
            options.path("timeout").asLong(),
            options.path("rpId").asString(),
            allowed,
            userVerification(options.path("userVerification")),
            null);
    return objectConverter.getJsonMapper().writeValueAsString(client().get(requestOptions));
  }

  private ClientPlatform client() {
    return new ClientPlatform(new Origin(origin), authenticator);
  }

  private UserVerificationRequirement userVerification(JsonNode requested) {
    if (!userVerification) {
      return UserVerificationRequirement.DISCOURAGED;
    }
    return requested.isString()
        ? UserVerificationRequirement.create(requested.asString())
        : UserVerificationRequirement.REQUIRED;
  }

  private static List<PublicKeyCredentialDescriptor> descriptors(JsonNode credentials) {
    List<PublicKeyCredentialDescriptor> descriptors = new ArrayList<>();
    for (JsonNode credential : credentials) {
      descriptors.add(
          new PublicKeyCredentialDescriptor(
              PublicKeyCredentialType.PUBLIC_KEY,
              DECODER.decode(credential.path("id").asString()),
              null));
    }
    return descriptors;
  }

  /** 서버 응답 본문을 통째로 받았으면 {@code result.publicKey}를 꺼낸다. */
  private static JsonNode publicKey(String json) {
    JsonNode node = JSON.readTree(json);
    if (node.path("result").path("publicKey").isObject()) {
      return node.path("result").path("publicKey");
    }
    return node.path("publicKey").isObject() ? node.path("publicKey") : node;
  }
}
