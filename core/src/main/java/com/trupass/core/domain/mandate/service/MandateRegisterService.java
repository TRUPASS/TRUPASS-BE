package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import com.trupass.core.domain.mandate.dto.MandateReqDTO;
import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.AllowedItem;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.service.PasskeyAssertionService;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.global.security.LoginSessions;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결제 권한 등록. 서명 준비에서 둔 서명 요청을 꺼내 패스키 서명을 검증하고, 서명 원본을 감사 보관소에 남긴 뒤 결제 권한을 저장한다.
 *
 * <p>순서: credential 형식 → 서명 요청(1회, 같은 로그인 세션) → 서명 검증 → 카드 재확인 → 감사 보관 → DB(한 트랜잭션). 감사 보관을 DB보다 먼저
 * 해서, 서명 원본이 남지 않은 권한은 생기지 않는다. 보관 뒤 DB 저장이 실패하면 감사 기록만 남는다(서명 시도 기록으로 둔다).
 *
 * <p>Redis와 파일 쓰기가 DB 트랜잭션에 들어가지 않게, 트랜잭션은 마지막 DB 단계에서만 연다.
 */
@Service
public class MandateRegisterService {
  private static final Logger log = LoggerFactory.getLogger(MandateRegisterService.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  static final String AUDIT_CONTENT_TYPE = "application/vnd.trupass.mandate-signature.v1+json";

  private final MandateSigningRequestStore signingRequestStore;
  private final PasskeyAssertionService passkeyAssertionService;
  private final PaymentMethodService paymentMethodService;
  private final MandateService mandateService;
  private final MandateRepository mandateRepository;
  private final MandateUsage mandateUsage;
  private final TransactionTemplate transaction;
  private final PasskeyRelyingParty relyingParty;
  private final Clock clock;

  public MandateRegisterService(
      MandateSigningRequestStore signingRequestStore,
      PasskeyAssertionService passkeyAssertionService,
      PaymentMethodService paymentMethodService,
      MandateService mandateService,
      MandateRepository mandateRepository,
      MandateUsage mandateUsage,
      PlatformTransactionManager transactionManager,
      PasskeyRelyingParty relyingParty,
      Clock clock) {
    this.signingRequestStore = signingRequestStore;
    this.passkeyAssertionService = passkeyAssertionService;
    this.paymentMethodService = paymentMethodService;
    this.mandateService = mandateService;
    this.mandateRepository = mandateRepository;
    this.mandateUsage = mandateUsage;
    this.transaction = new TransactionTemplate(transactionManager);
    this.relyingParty = relyingParty;
    this.clock = clock;
  }

  /**
   * 에러: credential 형식 · 서명 검증 실패 MANDATE400_2, 서명 요청 없음 · 다른 세션 MANDATE410_1, 유효기간 끝 날짜가 이미 지남
   * MANDATE400_1, 서명 요청 저장소 장애 MANDATE503_1, 카드가 삭제됨 PAYMENT404_2, 감사 보관 실패 MANDATE500_1.
   */
  public MandateResDTO.Mandate register(Long userId, MandateReqDTO.Register request) {
    // 형식이 틀린 요청으로 서명 요청을 소모하지 않게 먼저 본다.
    String assertionJson =
        signatureCheck(() -> passkeyAssertionService.assertionJson(request.credential()));

    String sessionId = LoginSessions.id();
    MandateSigningRequestStore.SigningRequest signingRequest =
        signingRequestStore
            .take(userId)
            .filter(found -> found.signingRequestId().equals(request.signingRequestId()))
            .filter(found -> found.sessionId().equals(sessionId))
            .orElseThrow(() -> new GeneralException(MandateErrorCode.SIGNING_REQUEST_EXPIRED));

    // 서명 준비를 자정 전에 하고 등록을 자정 뒤에 하면 끝 날짜가 이미 지났을 수 있다(CUSTOM 끝 날짜가 서명 준비한 날일 때).
    // 기존 권한을 닫기 전에 거절해야 유효한 권한과 카드 연결이 그대로 남는다. 끝 날짜가 오늘이면 그날 하루는 유효하므로 받는다.
    Instant now = clock.instant();
    LocalDate today = LocalDate.ofInstant(now, SEOUL);
    if (signingRequest.document().validUntil().isBefore(today)) {
      throw new GeneralException(MandateErrorCode.INVALID_VALIDITY);
    }

    PasskeyAssertionService.Verified verified =
        signatureCheck(() ->
            passkeyAssertionService.verify(
                userId, assertionJson, MandatePayload.sha256(signingRequest.signedPayload())));

    // 서명 준비 뒤에 카드를 지웠을 수 있다.
    paymentMethodService.activeCard(userId, signingRequest.paymentMethodId());

    // 월 한도는 권한을 새로 등록해도 이어서 센다. 저장한 뒤에 조회하다 실패하면 등록됐는데도 에러로 보이므로 먼저 읽는다.
    long monthlyUsedAmount = mandateUsage.usedThisMonth(userId, now);

    AuditClientResDTO.Stored stored = storeAudit(userId, signingRequest, verified, now);

    Mandate saved =
        transaction.execute(status -> save(userId, signingRequest, verified, stored, now, today));
    log.info(
        "결제 권한을 등록했다. userId={}, mandateId={}, passkeyId={}",
        userId,
        saved.getId(),
        verified.passkeyId());
    return MandateResDTO.Mandate.of(saved, today, monthlyUsedAmount);
  }

  private Mandate save(
      Long userId,
      MandateSigningRequestStore.SigningRequest signingRequest,
      PasskeyAssertionService.Verified verified,
      AuditClientResDTO.Stored stored,
      Instant now,
      LocalDate today) {
    // 기존 권한은 잠그고 읽는다. 폐기가 먼저 커밋했으면 기다렸다가 빈 값을 받아, 이미 폐기한 행의 폐기 시각을 덮어쓰지 않는다.
    mandateRepository
        .findActiveForUpdate(userId)
        .ifPresent(previous -> {
          previous.close(today, now);
          // 새 ACTIVE 권한을 넣기 전에 반영한다(사용자당 ACTIVE 하나인 unique 인덱스).
          mandateRepository.saveAndFlush(previous);
          paymentMethodService.unlinkMandate(
              userId, previous.getPaymentMethodId(), previous.getId());
        });

    MandateDocument document = signingRequest.document();
    Mandate mandate =
        mandateRepository.saveAndFlush(
            new Mandate(
                userId,
                signingRequest.paymentMethodId(),
                signingRequest.signingRequestId(),
                new Mandate.Terms(
                    document.holderName(),
                    document.email(),
                    document.cardCompany(),
                    document.cardLast4(),
                    document.perPaymentLimit(),
                    document.monthlyLimit(),
                    document.allowedItems().contains(AllowedItem.FLIGHT),
                    document.allowedItems().contains(AllowedItem.STAY),
                    document.allowedItems().contains(AllowedItem.EXPERIENCE),
                    signingRequest.termType(),
                    document.validFrom(),
                    document.validUntil(),
                    document.approvalMode()),
                new Mandate.Signature(
                    signingRequest.signedPayload(),
                    verified.assertionJson(),
                    verified.passkeyId(),
                    verified.deviceName(),
                    stored.location(),
                    stored.sha256(),
                    now)));
    paymentMethodService.linkMandate(
        userId, signingRequest.paymentMethodId(), mandate.getId(), document.validUntil());
    return mandate;
  }

  /**
   * 서명 원문 · 서명 값과, 그 서명을 확인한 공개키(attestedCredentialData) · RP ID를 함께 남긴다. 공개키는 패스키 행에만 있어서, 패스키를
   * 지우거나 탈퇴한 뒤에도 이 기록만으로 서명을 다시 검증하려면 여기에 같이 있어야 한다. 공개키는 비밀값이 아니다.
   *
   * <p>다시 검증할 때: challenge = signedPayload(UTF-8)의 SHA-256, RP ID = rpId, origin = assertion 의
   * clientDataJSON 안의 값. 서명 횟수(sign count)는 보지 않는다.
   */
  private AuditClientResDTO.Stored storeAudit(
      Long userId,
      MandateSigningRequestStore.SigningRequest signingRequest,
      PasskeyAssertionService.Verified verified,
      Instant now) {
    Map<String, Object> record = new LinkedHashMap<>();
    record.put("userId", userId);
    record.put("signingRequestId", signingRequest.signingRequestId());
    record.put("passkeyId", verified.passkeyId());
    record.put("attestedCredentialData", verified.attestedCredentialData());
    record.put("rpId", relyingParty.rpId());
    record.put("signedPayload", signingRequest.signedPayload());
    record.put("assertion", MAPPER.readTree(verified.assertionJson()));
    record.put("signedAt", now.toString());
    byte[] payload = MAPPER.writeValueAsString(record).getBytes(StandardCharsets.UTF_8);
    try {
      return mandateService.storeMandate(
          new AuditClientReqDTO.Mandate(
              null, signingRequest.signingRequestId(), AUDIT_CONTENT_TYPE, payload, now));
    } catch (GeneralException e) {
      throw e;
    } catch (RuntimeException e) {
      log.error("결제 권한 서명 원본을 보관하지 못했다. userId={}", userId, e);
      throw new GeneralException(MandateErrorCode.AUDIT_WRITE_FAILED, e);
    }
  }

  /** 패스키 서명 확인 실패(PASSKEY400_2)를 결제 권한 에러(MANDATE400_2)로 바꾼다. */
  private static <T> T signatureCheck(Supplier<T> check) {
    try {
      return check.get();
    } catch (GeneralException e) {
      if (e.getErrorCode() == PasskeyErrorCode.VERIFICATION_FAILED) {
        throw new GeneralException(MandateErrorCode.INVALID_SIGNATURE, e);
      }
      throw e;
    }
  }
}
