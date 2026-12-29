package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.TermsSignature;
import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.service.MandateService;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.service.PasskeyAssertionService;
import com.trupass.core.domain.passkey.service.PasskeyService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.global.security.LoginSessions;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 자동 결제의 조건 전체에 패스키로 서명받는다.
 *
 * <p>나중에 사용자 없이 결제하므로, 무엇에 동의했는지 나중에도 증명할 수 있어야 한다. 그래서 서명 원본을 감사 보관소에 남긴 다음에만 저장한다. 외부 호출이 있어 트랜잭션
 * 밖에서 부른다.
 */
@Component
class TermsSigner {
  private static final Logger log = LoggerFactory.getLogger(TermsSigner.class);
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final SecureRandom RANDOM = new SecureRandom();

  private final SigningRequestStore signingRequests;
  private final PasskeyService passkeyService;
  private final PasskeyAssertionService passkeyAssertionService;
  private final PasskeyRelyingParty relyingParty;
  private final MandateService mandateService;

  TermsSigner(
      SigningRequestStore signingRequests,
      PasskeyService passkeyService,
      PasskeyAssertionService passkeyAssertionService,
      PasskeyRelyingParty relyingParty,
      MandateService mandateService) {
    this.signingRequests = signingRequests;
    this.passkeyService = passkeyService;
    this.passkeyAssertionService = passkeyAssertionService;
    this.relyingParty = relyingParty;
    this.mandateService = mandateService;
  }

  /** 서명할 원문과 패스키 옵션. */
  record Prepared(
      String signingRequestId,
      String signedPayload,
      StepUpResDTO.RequestOptions publicKey,
      Instant expiresAt) {}

  /** 확인한 서명과 서명한 조건. */
  record Signed<T>(
      SigningRequestStore.SigningRequest<T> request, PasskeyAssertionService.Verified verified) {
    T terms() {
      return request.terms();
    }
  }

  /**
   * 서명 요청을 만든다. DB에는 아무것도 저장하지 않는다.
   *
   * @param payload 서명 요청 ID와 발급 시각을 받아 원문을 만든다
   */
  <T> Prepared prepare(
      SignedKind kind,
      Long userId,
      T terms,
      Instant now,
      BiFunction<String, Instant, String> payload) {
    byte[] random = new byte[16];
    RANDOM.nextBytes(random);
    String signingRequestId = kind.idPrefix() + SignedPayload.base64Url(random);
    String signedPayload = payload.apply(signingRequestId, now);
    StepUpResDTO.RequestOptions publicKey =
        passkeyService.authenticationOptions(userId, SignedPayload.challenge(signedPayload));
    signingRequests.save(
        kind,
        userId,
        new SigningRequestStore.SigningRequest<>(
            signingRequestId, LoginSessions.id(), signedPayload, terms));
    return new Prepared(
        signingRequestId, signedPayload, publicKey, now.plus(signingRequests.ttl()));
  }

  /**
   * 서명을 확인한다. 서명 요청은 한 번만, 준비한 로그인 세션에서만 쓸 수 있다.
   *
   * @throws GeneralException 서명을 확인하지 못하면 {@code AUTOPAY400_1}, 서명 요청이 없으면 {@code AUTOPAY410_1}
   */
  <T> Signed<T> verify(
      SignedKind kind,
      Long userId,
      String signingRequestId,
      JsonNode credential,
      Class<T> termsType) {
    // 형식이 틀린 요청으로 서명 요청을 소모하지 않게 먼저 본다.
    String assertion = signatureCheck(() -> passkeyAssertionService.assertionJson(credential));
    String sessionId = LoginSessions.id();
    SigningRequestStore.SigningRequest<T> request =
        signingRequests
            .take(kind, userId, termsType)
            .filter(found -> found.signingRequestId().equals(signingRequestId))
            .filter(found -> found.sessionId().equals(sessionId))
            .orElseThrow(() -> new GeneralException(AutoPaymentErrorCode.SIGNING_REQUEST_EXPIRED));
    PasskeyAssertionService.Verified verified =
        signatureCheck(() ->
            passkeyAssertionService.verify(
                userId, assertion, SignedPayload.challenge(request.signedPayload())));
    return new Signed<>(request, verified);
  }

  /**
   * 서명 원문 · 서명 값과 그 서명을 확인한 공개키를 감사 보관소에 함께 남긴다. 패스키를 지운 뒤에도 이 기록만으로 서명을 다시 검증할 수 있다.
   *
   * @throws GeneralException 보관하지 못하면 {@code MANDATE500_1}
   */
  TermsSignature store(SignedKind kind, Long userId, Signed<?> signed, Instant signedAt) {
    SigningRequestStore.SigningRequest<?> signing = signed.request();
    PasskeyAssertionService.Verified verified = signed.verified();
    AuditClientResDTO.Stored stored = storeAudit(kind, userId, signing, verified, signedAt);
    return new TermsSignature(
        signing.signingRequestId(),
        signing.signedPayload(),
        verified.assertionJson(),
        verified.passkeyId(),
        stored.location(),
        stored.sha256());
  }

  private AuditClientResDTO.Stored storeAudit(
      SignedKind kind,
      Long userId,
      SigningRequestStore.SigningRequest<?> signing,
      PasskeyAssertionService.Verified verified,
      Instant now) {
    Map<String, Object> record = new LinkedHashMap<>();
    record.put("userId", userId);
    record.put("signingRequestId", signing.signingRequestId());
    record.put("passkeyId", verified.passkeyId());
    record.put("attestedCredentialData", verified.attestedCredentialData());
    record.put("rpId", relyingParty.rpId());
    record.put("signedPayload", signing.signedPayload());
    record.put("assertion", MAPPER.readTree(verified.assertionJson()));
    record.put("signedAt", now.toString());
    byte[] payload = MAPPER.writeValueAsString(record).getBytes(StandardCharsets.UTF_8);
    try {
      return mandateService.storeMandate(
          new AuditClientReqDTO.Mandate(
              null, signing.signingRequestId(), kind.auditContentType(), payload, now));
    } catch (GeneralException e) {
      throw e;
    } catch (RuntimeException e) {
      log.error("{} signature not stored: user={}", kind, userId, e);
      throw new GeneralException(MandateErrorCode.AUDIT_WRITE_FAILED, e);
    }
  }

  private static <T> T signatureCheck(Supplier<T> check) {
    try {
      return check.get();
    } catch (GeneralException e) {
      if (e.getErrorCode() == PasskeyErrorCode.VERIFICATION_FAILED) {
        throw new GeneralException(AutoPaymentErrorCode.INVALID_SIGNATURE, e);
      }
      throw e;
    }
  }
}
