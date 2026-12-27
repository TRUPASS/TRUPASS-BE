package com.trupass.core.domain.mandate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.trupass.core.domain.mandate.client.dto.AuditClientReqDTO;
import com.trupass.core.domain.mandate.client.dto.AuditClientResDTO;
import com.trupass.core.domain.mandate.dto.MandateReqDTO;
import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.AllowedItem;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.service.PasskeyAssertionService;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.PasskeyTestProperties;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class MandateRegisterServiceTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  /** 한국 시간 2026-11-10 14:08 */
  private static final Instant NOW = Instant.parse("2026-11-10T05:08:00Z");

  private static final String PAYLOAD =
      "{\"type\":\"trupass.mandate.v1\",\"signingRequestId\":\"msr_1\"}";
  private static final String ASSERTION = "{\"id\":\"cred-1\",\"type\":\"public-key\"}";

  private final MandateSigningRequestStore store = mock(MandateSigningRequestStore.class);
  private final PasskeyAssertionService assertionService = mock(PasskeyAssertionService.class);
  private final PaymentMethodService paymentMethodService = mock(PaymentMethodService.class);
  private final MandateService mandateService = mock(MandateService.class);
  private final MandateRepository repository = mock(MandateRepository.class);
  private final MandateUsage mandateUsage = mock(MandateUsage.class);
  private final MandateRegisterService service =
      new MandateRegisterService(
          store,
          assertionService,
          paymentMethodService,
          mandateService,
          repository,
          mandateUsage,
          mock(PlatformTransactionManager.class),
          PasskeyRelyingParty.resolve(
              PasskeyTestProperties.passkey(), List.of(PasskeyTestAuthenticator.ORIGIN)),
          new MutableClock(NOW));
  private final AtomicLong ids = new AtomicLong(20);

  @BeforeEach
  void setUp() {
    loginSession("session-a");
    given(assertionService.assertionJson(any())).willReturn(ASSERTION);
    given(store.take(7L)).willReturn(Optional.of(signingRequest("msr_1", "session-a")));
    given(assertionService.verify(eq(7L), eq(ASSERTION), any()))
        .willReturn(
            new PasskeyAssertionService.Verified(11L, ASSERTION, "cHVibGljLWtleQ", "Mac · Chrome"));
    given(mandateService.storeMandate(any()))
        .willReturn(new AuditClientResDTO.Stored("/audit/mandates.jsonl#0", "a".repeat(64)));
    given(repository.findActiveForUpdate(7L)).willReturn(Optional.empty());
    given(repository.saveAndFlush(any()))
        .willAnswer(invocation -> {
          Mandate mandate = invocation.getArgument(0);
          if (mandate.getId() == null) {
            ReflectionTestUtils.setField(mandate, "id", ids.incrementAndGet());
          }
          return mandate;
        });
  }

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void 이번_달에_이미_결제했으면_새_권한의_사용액도_그_금액부터_시작한다() {
    given(mandateUsage.usedThisMonth(7L, NOW)).willReturn(500_000L);

    assertThat(service.register(7L, request("msr_1")).monthlyUsedAmount()).isEqualTo(500_000L);
  }

  @Test
  void 원문_해시로_서명을_검증하고_원본을_보관한_뒤_권한을_저장하고_카드를_묶는다() throws Exception {
    var response = service.register(7L, request("msr_1"));

    verify(assertionService).verify(7L, ASSERTION, MandatePayload.sha256(PAYLOAD));
    verify(paymentMethodService).activeCard(7L, 3L);

    // 감사 기록에는 서명 원문과 서명 값이 같이 들어간다
    ArgumentCaptor<AuditClientReqDTO.Mandate> audit =
        ArgumentCaptor.forClass(AuditClientReqDTO.Mandate.class);
    verify(mandateService).storeMandate(audit.capture());
    assertThat(audit.getValue().mandateId()).isEqualTo("msr_1");
    assertThat(audit.getValue().signedAt()).isEqualTo(NOW);
    JsonNode record =
        MAPPER.readTree(new String(audit.getValue().payload(), StandardCharsets.UTF_8));
    assertThat(record.get("userId").asLong()).isEqualTo(7L);
    assertThat(record.get("passkeyId").asLong()).isEqualTo(11L);
    // 패스키를 지운 뒤에도 다시 검증할 수 있게 공개키와 RP ID를 같이 남긴다
    assertThat(record.get("attestedCredentialData").asString()).isEqualTo("cHVibGljLWtleQ");
    assertThat(record.get("rpId").asString()).isEqualTo(PasskeyTestAuthenticator.RP_ID);
    assertThat(record.get("signedPayload").asString()).isEqualTo(PAYLOAD);
    assertThat(record.get("assertion").get("id").asString()).isEqualTo("cred-1");

    ArgumentCaptor<Mandate> saved = ArgumentCaptor.forClass(Mandate.class);
    verify(repository).saveAndFlush(saved.capture());
    Mandate mandate = saved.getValue();
    assertThat(mandate.getSigningRequestId()).isEqualTo("msr_1");
    assertThat(mandate.getSignedPayload()).isEqualTo(PAYLOAD);
    assertThat(mandate.getAssertion()).isEqualTo(ASSERTION);
    assertThat(mandate.getPasskeyId()).isEqualTo(11L);
    assertThat(mandate.getPasskeyDeviceName()).isEqualTo("Mac · Chrome");
    assertThat(mandate.getAuditLocation()).isEqualTo("/audit/mandates.jsonl#0");
    verify(paymentMethodService).linkMandate(7L, 3L, 21L, LocalDate.parse("2027-11-09"));

    assertThat(response.mandateId()).isEqualTo(21L);
    assertThat(response.mandateNo()).isEqualTo("TP-M-26111021");
    assertThat(response.holderName()).isEqualTo("김여행");
    assertThat(response.paymentMethod().paymentMethodId()).isEqualTo(3L);
    assertThat(response.paymentMethod().cardLast4()).isEqualTo("4821");
    assertThat(response.allowFlight()).isTrue();
    assertThat(response.allowStay()).isTrue();
    assertThat(response.allowExperience()).isFalse();
    assertThat(response.termType()).isEqualTo(TermType.ONE_YEAR);
    assertThat(response.validFrom()).isEqualTo(LocalDate.parse("2026-11-10"));
    assertThat(response.validUntil()).isEqualTo(LocalDate.parse("2027-11-09"));
    assertThat(response.status()).isEqualTo(MandateStatus.ACTIVE);
    assertThat(response.signedAt()).isEqualTo(NOW);
    assertThat(response.revokedAt()).isNull();
  }

  @Test
  void 이전_ACTIVE_권한은_먼저_REVOKED로_반영하고_카드_연결을_푼_뒤_새_권한을_넣는다() {
    Mandate previous = MandateTestData.active(7L, 5L, "msr_old");
    ReflectionTestUtils.setField(previous, "id", 9L);
    given(repository.findActiveForUpdate(7L)).willReturn(Optional.of(previous));

    service.register(7L, request("msr_1"));

    assertThat(previous.getStatus()).isEqualTo(MandateStatus.REVOKED);
    assertThat(previous.getRevokedAt()).isEqualTo(NOW);
    InOrder order = inOrder(repository, paymentMethodService);
    order.verify(repository).saveAndFlush(previous);
    order.verify(paymentMethodService).unlinkMandate(7L, 5L, 9L);
    order.verify(repository).saveAndFlush(any(Mandate.class));
    order.verify(paymentMethodService).linkMandate(eq(7L), eq(3L), anyLong(), any());
  }

  @Test
  void credential_형식이_틀리면_서명_요청을_소모하지_않고_MANDATE400_2() {
    given(assertionService.assertionJson(any()))
        .willThrow(new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED));

    assertError(() -> service.register(7L, request("msr_1")), MandateErrorCode.INVALID_SIGNATURE);
    verifyNoInteractions(store, mandateService, repository);
  }

  @Test
  void 서명_요청이_없거나_ID나_로그인_세션이_다르면_MANDATE410_1() {
    given(store.take(7L)).willReturn(Optional.empty());
    assertError(
        () -> service.register(7L, request("msr_1")), MandateErrorCode.SIGNING_REQUEST_EXPIRED);

    given(store.take(7L)).willReturn(Optional.of(signingRequest("msr_other", "session-a")));
    assertError(
        () -> service.register(7L, request("msr_1")), MandateErrorCode.SIGNING_REQUEST_EXPIRED);

    given(store.take(7L)).willReturn(Optional.of(signingRequest("msr_1", "session-b")));
    assertError(
        () -> service.register(7L, request("msr_1")), MandateErrorCode.SIGNING_REQUEST_EXPIRED);

    verify(assertionService, never()).verify(anyLong(), any(), any());
    verifyNoInteractions(mandateService, repository);
  }

  @Test
  void 서명_준비_뒤_자정이_지나_끝_날짜가_이미_지났으면_기존_권한을_건드리지_않고_MANDATE400_1() {
    // 2026-11-09 23:59에 끝 날짜를 그날로 서명 준비하고, 2026-11-10에 등록한다
    given(store.take(7L))
        .willReturn(
            Optional.of(signingRequest("msr_1", "session-a", LocalDate.parse("2026-11-09"))));

    assertError(() -> service.register(7L, request("msr_1")), MandateErrorCode.INVALID_VALIDITY);
    verify(assertionService, never()).verify(anyLong(), any(), any());
    verifyNoInteractions(mandateService, repository);
    verify(paymentMethodService, never()).unlinkMandate(anyLong(), anyLong(), anyLong());
  }

  @Test
  void 끝_날짜가_오늘이면_등록한다() {
    given(store.take(7L))
        .willReturn(
            Optional.of(signingRequest("msr_1", "session-a", LocalDate.parse("2026-11-10"))));

    var response = service.register(7L, request("msr_1"));

    assertThat(response.validUntil()).isEqualTo(LocalDate.parse("2026-11-10"));
  }

  @Test
  void 서명_검증에_실패하면_보관도_저장도_하지_않고_MANDATE400_2() {
    given(assertionService.verify(eq(7L), eq(ASSERTION), any()))
        .willThrow(new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED));

    assertError(() -> service.register(7L, request("msr_1")), MandateErrorCode.INVALID_SIGNATURE);
    verifyNoInteractions(mandateService, repository);
  }

  @Test
  void 서명_준비_뒤에_카드를_지웠으면_보관도_저장도_하지_않고_PAYMENT404_2() {
    given(paymentMethodService.activeCard(7L, 3L))
        .willThrow(new GeneralException(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));

    assertError(
        () -> service.register(7L, request("msr_1")), PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND);
    verifyNoInteractions(mandateService, repository);
  }

  @Test
  void 원본을_보관하지_못하면_저장하지_않고_MANDATE500_1() {
    given(mandateService.storeMandate(any())).willThrow(new IllegalStateException("disk full"));

    assertError(() -> service.register(7L, request("msr_1")), MandateErrorCode.AUDIT_WRITE_FAILED);
    verifyNoInteractions(repository);
    verify(paymentMethodService, never()).linkMandate(anyLong(), anyLong(), anyLong(), any());
  }

  private static MandateReqDTO.Register request(String signingRequestId) {
    return new MandateReqDTO.Register(signingRequestId, MAPPER.readTree("{\"id\":\"cred-1\"}"));
  }

  private static MandateSigningRequestStore.SigningRequest signingRequest(
      String signingRequestId, String sessionId) {
    return signingRequest(signingRequestId, sessionId, LocalDate.parse("2027-11-09"));
  }

  private static MandateSigningRequestStore.SigningRequest signingRequest(
      String signingRequestId, String sessionId, LocalDate validUntil) {
    return new MandateSigningRequestStore.SigningRequest(
        signingRequestId,
        sessionId,
        3L,
        Instant.parse("2026-11-10T05:07:00Z"),
        PAYLOAD,
        new MandateDocument(
            "김여행",
            "user@example.com",
            "한울카드",
            "4821",
            2_000_000L,
            5_000_000L,
            List.of(AllowedItem.FLIGHT, AllowedItem.STAY),
            LocalDate.parse("2026-11-10"),
            validUntil,
            ApprovalMode.AUTO_WITHIN_LIMIT),
        TermType.ONE_YEAR);
  }

  private static void loginSession(String sessionId) {
    Jwt jwt =
        Jwt.withTokenValue("token")
            .header("alg", "HS256")
            .subject("7")
            .claim("sid", sessionId)
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
  }

  private static void assertError(ThrowingCallable call, BaseErrorCode expected) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }

  /** 이전 권한. */
  private static final class MandateTestData {
    static Mandate active(Long userId, Long paymentMethodId, String signingRequestId) {
      return new Mandate(
          userId,
          paymentMethodId,
          signingRequestId,
          new Mandate.Terms(
              "김여행",
              "user@example.com",
              "한울카드",
              "1111",
              1_000_000L,
              1_000_000L,
              true,
              false,
              false,
              TermType.ONE_YEAR,
              LocalDate.parse("2026-06-01"),
              LocalDate.parse("2027-05-31"),
              ApprovalMode.PASSKEY_EVERY_PAYMENT),
          new Mandate.Signature(
              "{}",
              "{}",
              11L,
              null,
              "/audit/mandates.jsonl#0",
              "b".repeat(64),
              Instant.parse("2026-06-01T00:00:00Z")));
    }
  }
}
