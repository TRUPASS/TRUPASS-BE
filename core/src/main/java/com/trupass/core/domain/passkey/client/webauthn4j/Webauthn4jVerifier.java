package com.trupass.core.domain.passkey.client.webauthn4j;

import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.webauthn4j.WebAuthnManager;
import com.webauthn4j.converter.AttestedCredentialDataConverter;
import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.credential.CredentialRecord;
import com.webauthn4j.credential.CredentialRecordImpl;
import com.webauthn4j.data.AuthenticationData;
import com.webauthn4j.data.AuthenticationParameters;
import com.webauthn4j.data.AuthenticatorTransport;
import com.webauthn4j.data.PublicKeyCredentialParameters;
import com.webauthn4j.data.PublicKeyCredentialType;
import com.webauthn4j.data.RegistrationData;
import com.webauthn4j.data.RegistrationParameters;
import com.webauthn4j.data.attestation.authenticator.AttestedCredentialData;
import com.webauthn4j.data.attestation.authenticator.AuthenticatorData;
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier;
import com.webauthn4j.data.attestation.statement.NoneAttestationStatement;
import com.webauthn4j.data.client.CollectedClientData;
import com.webauthn4j.data.client.Origin;
import com.webauthn4j.data.client.challenge.DefaultChallenge;
import com.webauthn4j.server.ServerProperty;
import com.webauthn4j.util.exception.WebAuthnException;
import com.webauthn4j.verifier.exception.BadOriginException;
import com.webauthn4j.verifier.exception.BadRpIdException;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;

/**
 * webauthn4j로 WebAuthn 응답을 검증한다. webauthn4j 타입은 이 클래스 밖으로 나가지 않는다.
 *
 * <p>attestation은 받지 않는다({@code none}). 인증기 종류를 가리지 않고, 사용자 확인(UV)과 사용자 존재(UP)는 반드시 요구한다.
 *
 * <p>요청 쪽 문제(깨진 JSON, 서명 불일치, 다른 origin 등)는 모두 {@code PASSKEY400_2}로 바꾼다. 라이브러리가 입력에 따라 {@code
 * NullPointerException} 같은 예외도 던지므로 {@code RuntimeException}을 통째로 받는다. challenge와 credential JSON은
 * 로그에 남기지 않는다.
 */
public class Webauthn4jVerifier implements WebAuthnVerifier {
  private static final Logger log = LoggerFactory.getLogger(Webauthn4jVerifier.class);
  private static final List<PublicKeyCredentialParameters> PUB_KEY_CRED_PARAMS =
      List.of(
          new PublicKeyCredentialParameters(
              PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.ES256),
          new PublicKeyCredentialParameters(
              PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.RS256));
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
  private static final int LOGGED_TEXT_MAX = 200;

  private final PasskeyRelyingParty relyingParty;
  private final WebAuthnManager manager;
  private final AttestedCredentialDataConverter attestedCredentialDataConverter;

  /** 설정이 미완이어도 생성은 된다. RP ID와 origin은 호출할 때마다 읽는다. */
  public Webauthn4jVerifier(PasskeyRelyingParty relyingParty) {
    this.relyingParty = relyingParty;
    ObjectConverter objectConverter = new ObjectConverter();
    this.manager = WebAuthnManager.createNonStrictWebAuthnManager(objectConverter);
    this.attestedCredentialDataConverter = new AttestedCredentialDataConverter(objectConverter);
  }

  @Override
  public WebAuthnClientDTO.RegisteredCredential verifyRegistration(
      String credentialJson, byte[] challenge) {
    try {
      RegistrationData data =
          manager.verifyRegistrationResponseJSON(
              credentialJson,
              new RegistrationParameters(
                  serverProperty(challenge), PUB_KEY_CRED_PARAMS, true, true));
      AuthenticatorData<?> authenticatorData = data.getAttestationObject().getAuthenticatorData();
      AttestedCredentialData attested = authenticatorData.getAttestedCredentialData();
      return new WebAuthnClientDTO.RegisteredCredential(
          ENCODER.encodeToString(attested.getCredentialId()),
          ENCODER.encodeToString(attestedCredentialDataConverter.convert(attested)),
          authenticatorData.getSignCount(),
          authenticatorData.isFlagUV(),
          authenticatorData.isFlagBE(),
          authenticatorData.isFlagBS(),
          transportNames(data.getTransports()));
    } catch (RuntimeException e) {
      throw rejected(
          "등록 응답 검증",
          e,
          () -> manager.parseRegistrationResponseJSON(credentialJson).getCollectedClientData());
    }
  }

  @Override
  public WebAuthnClientDTO.AssertionResult verifyAssertion(
      String credentialJson, byte[] challenge, WebAuthnClientDTO.StoredCredential stored) {
    CredentialRecord credentialRecord = restore(stored);
    try {
      AuthenticationData data =
          manager.verifyAuthenticationResponseJSON(
              credentialJson,
              new AuthenticationParameters(
                  serverProperty(challenge), credentialRecord, null, true, true));
      AuthenticatorData<?> authenticatorData = data.getAuthenticatorData();
      byte[] userHandle = data.getUserHandle();
      return new WebAuthnClientDTO.AssertionResult(
          authenticatorData.getSignCount(),
          authenticatorData.isFlagBS(),
          userHandle == null || userHandle.length == 0 ? null : ENCODER.encodeToString(userHandle));
    } catch (RuntimeException e) {
      throw rejected(
          "인증 응답 검증",
          e,
          () -> manager.parseAuthenticationResponseJSON(credentialJson).getCollectedClientData());
    }
  }

  @Override
  public String credentialIdOf(String assertionJson) {
    try {
      byte[] credentialId =
          manager.parseAuthenticationResponseJSON(assertionJson).getCredentialId();
      if (credentialId == null || credentialId.length == 0) {
        throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
      }
      return ENCODER.encodeToString(credentialId);
    } catch (RuntimeException e) {
      throw rejected("인증 응답의 credential id 읽기", e, () -> null);
    }
  }

  private ServerProperty serverProperty(byte[] challenge) {
    Set<Origin> origins =
        relyingParty.origins().stream()
            .map(Origin::new)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    return ServerProperty.builder()
        .origins(origins)
        .rpId(relyingParty.rpId())
        .challenge(new DefaultChallenge(challenge))
        .build();
  }

  /**
   * DB에 저장해 둔 값으로 자격 증명을 되살린다. 여기서 나는 예외는 요청이 아니라 서버 데이터의 문제라서 {@code PASSKEY400_2}로 바꾸지 않고 500이 되게
   * 한다.
   */
  private CredentialRecord restore(WebAuthnClientDTO.StoredCredential stored) {
    try {
      AttestedCredentialData attested =
          attestedCredentialDataConverter.convert(DECODER.decode(stored.attestedCredentialData()));
      Objects.requireNonNull(attested.getCredentialId(), "credential id");
      Objects.requireNonNull(attested.getCOSEKey(), "COSE key");
      Set<AuthenticatorTransport> transports =
          stored.transports().stream()
              .map(AuthenticatorTransport::create)
              .collect(Collectors.toCollection(LinkedHashSet::new));
      return new CredentialRecordImpl(
          new NoneAttestationStatement(),
          stored.uvInitialized(),
          stored.backupEligible(),
          stored.backedUp(),
          stored.signCount(),
          attested,
          null,
          null,
          null,
          transports);
    } catch (RuntimeException e) {
      log.error("저장된 패스키 공개키 데이터를 되살리지 못했다.", e);
      throw new IllegalStateException("저장된 패스키 공개키 데이터를 읽지 못했다", e);
    }
  }

  /**
   * 라이브러리 호출에서 난 예외를 {@code PASSKEY400_2}로 바꾼다. 로그에는 예외 클래스 이름만 남긴다. origin · RP ID 불일치는 서버 설정이 틀린
   * 것일 수 있어 브라우저가 보낸 origin을 함께 남긴다.
   */
  private GeneralException rejected(
      String what, RuntimeException e, Supplier<CollectedClientData> clientData) {
    if (e instanceof GeneralException general) {
      return general;
    }
    if (e instanceof BadOriginException || e instanceof BadRpIdException) {
      log.warn(
          "패스키 {} 실패: {}. 설정한 RP ID · origin 과 맞지 않는다. 받은 origin={}, 설정 rpId={}, 설정 origins={}",
          what,
          e.getClass().getSimpleName(),
          receivedOrigin(clientData),
          relyingParty.rpId(),
          relyingParty.origins());
    } else if (e instanceof WebAuthnException || e instanceof JacksonException) {
      log.warn("패스키 {} 실패: {}", what, e.getClass().getSimpleName());
    } else {
      // 라이브러리가 입력 검사 없이 던진 예외다. 라이브러리 버그를 알아볼 수 있게 메시지까지 남긴다(스택 트레이스는 뺀다).
      log.warn("패스키 {} 실패: {} ({})", what, e.getClass().getName(), printable(e.getMessage()));
    }
    return new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
  }

  private static String receivedOrigin(Supplier<CollectedClientData> clientData) {
    try {
      CollectedClientData collected = clientData.get();
      if (collected == null || collected.getOrigin() == null) {
        return "(알 수 없음)";
      }
      return printable(collected.getOrigin().toString());
    } catch (RuntimeException e) {
      return "(알 수 없음)";
    }
  }

  /** 요청에서 온 문자열을 로그에 넣기 전에 줄바꿈 같은 제어 문자를 지우고 길이를 줄인다. */
  private static String printable(String text) {
    if (text == null) {
      return "";
    }
    String cleaned = text.replaceAll("\\p{Cntrl}", "?");
    return cleaned.length() <= LOGGED_TEXT_MAX ? cleaned : cleaned.substring(0, LOGGED_TEXT_MAX);
  }

  private static List<String> transportNames(Set<AuthenticatorTransport> transports) {
    if (transports == null) {
      return List.of();
    }
    return transports.stream().map(AuthenticatorTransport::getValue).sorted().toList();
  }
}
