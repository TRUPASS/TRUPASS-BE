package com.trupass.core.domain.mandate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.trupass.core.domain.mandate.dto.MandateReqDTO;
import com.trupass.core.domain.mandate.entity.enums.AllowedItem;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.service.PasskeyService;
import com.trupass.core.domain.payment.dto.PaymentMethodResDTO;
import com.trupass.core.domain.payment.entity.enums.CardType;
import com.trupass.core.domain.payment.entity.enums.PaymentMethodStatus;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class MandateSigningServiceTest {
  /** 한국 시간 2026-11-10 14:07 */
  private static final Instant NOW = Instant.parse("2026-11-10T05:07:00Z");

  private final UserService userService = mock(UserService.class);
  private final PaymentMethodService paymentMethodService = mock(PaymentMethodService.class);
  private final PasskeyService passkeyService = mock(PasskeyService.class);
  private final MandateSigningRequestStore store = mock(MandateSigningRequestStore.class);
  private final MandateSigningService service =
      new MandateSigningService(
          userService, paymentMethodService, passkeyService, store, new MutableClock(NOW));

  @BeforeEach
  void setUp() {
    loginSession("session-a");
    given(userService.getMe(7L)).willReturn(me("김여행", "여행자"));
    given(paymentMethodService.activeCard(7L, 3L)).willReturn(card());
    given(passkeyService.authenticationOptions(anyLong(), any()))
        .willAnswer(invocation ->
            new StepUpResDTO.RequestOptions(
                "challenge", 60_000, "localhost", List.of(), "required"));
    given(store.ttl()).willReturn(Duration.ofMinutes(5));
  }

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void 원문을_만들고_그_해시로_패스키_옵션을_받아_세션에_묶어_저장한다() {
    var response = service.prepare(7L, request(TermType.ONE_YEAR, null));

    ArgumentCaptor<byte[]> challenge = ArgumentCaptor.forClass(byte[].class);
    verify(passkeyService).authenticationOptions(eq(7L), challenge.capture());
    assertThat(challenge.getValue()).isEqualTo(MandatePayload.sha256(response.signedPayload()));

    ArgumentCaptor<MandateSigningRequestStore.SigningRequest> saved =
        ArgumentCaptor.forClass(MandateSigningRequestStore.SigningRequest.class);
    verify(store).save(eq(7L), saved.capture());
    assertThat(saved.getValue().signingRequestId()).isEqualTo(response.signingRequestId());
    assertThat(saved.getValue().sessionId()).isEqualTo("session-a");
    assertThat(saved.getValue().paymentMethodId()).isEqualTo(3L);
    assertThat(saved.getValue().signedPayload()).isEqualTo(response.signedPayload());
    assertThat(saved.getValue().termType()).isEqualTo(TermType.ONE_YEAR);

    var document = response.document();
    assertThat(document.holderName()).isEqualTo("김여행");
    assertThat(document.email()).isEqualTo("user@example.com");
    assertThat(document.cardCompany()).isEqualTo("한울카드");
    assertThat(document.cardLast4()).isEqualTo("4821");
    assertThat(document.allowedItems()).containsExactly(AllowedItem.FLIGHT, AllowedItem.STAY);
    assertThat(document.validFrom()).isEqualTo(LocalDate.parse("2026-11-10"));
    assertThat(document.validUntil()).isEqualTo(LocalDate.parse("2027-11-09"));
    assertThat(response.signingRequestId()).startsWith("msr_");
    assertThat(response.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
  }

  @Test
  void Google_이름이_없으면_닉네임으로_발급한다() {
    given(userService.getMe(7L)).willReturn(me(null, "여행자"));

    assertThat(service.prepare(7L, request(TermType.ONE_YEAR, null)).document().holderName())
        .isEqualTo("여행자");
  }

  @Test
  void 내_결제수단이_아니면_패스키를_보지_않고_저장하지_않는다() {
    given(paymentMethodService.activeCard(7L, 3L))
        .willThrow(new GeneralException(PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND));

    assertError(
        () -> service.prepare(7L, request(TermType.ONE_YEAR, null)),
        PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND);
    verifyNoInteractions(passkeyService, store);
  }

  @Test
  void 직접_입력한_유효기간이_1년을_넘으면_저장하지_않는다() {
    assertError(
        () -> service.prepare(7L, request(TermType.CUSTOM, LocalDate.parse("2027-11-10"))),
        MandateErrorCode.INVALID_VALIDITY);
    verifyNoInteractions(passkeyService, store);
  }

  @Test
  void 패스키가_없으면_저장하지_않는다() {
    given(passkeyService.authenticationOptions(anyLong(), any()))
        .willThrow(new GeneralException(PasskeyErrorCode.NO_PASSKEY));

    assertError(
        () -> service.prepare(7L, request(TermType.ONE_YEAR, null)), PasskeyErrorCode.NO_PASSKEY);
    verify(store, never()).save(anyLong(), any());
  }

  private static MandateReqDTO.SigningOptions request(TermType termType, LocalDate validUntil) {
    return new MandateReqDTO.SigningOptions(
        3L,
        2_000_000L,
        5_000_000L,
        true,
        true,
        false,
        termType,
        validUntil,
        ApprovalMode.PASSKEY_EVERY_PAYMENT);
  }

  private static UserResDTO.Me me(String name, String nickname) {
    return new UserResDTO.Me(
        7L,
        "user@example.com",
        name,
        null,
        nickname,
        null,
        null,
        List.of(),
        new UserResDTO.AgreementStatus(true, true, false, null, List.of(), false),
        true,
        NOW);
  }

  private static PaymentMethodResDTO.PaymentMethodInfo card() {
    return new PaymentMethodResDTO.PaymentMethodInfo(
        3L, "한울카드", CardType.CREDIT, "4821", null, null, PaymentMethodStatus.ACTIVE, false, NOW);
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
}
