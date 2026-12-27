package com.trupass.core.domain.mandate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class MandateQueryServiceTest {

  private static final Long USER_ID = 1L;
  // KST 2026-11-10 14:07
  private static final Instant SIGNED_AT = Instant.parse("2026-11-10T05:07:00Z");
  private static final LocalDate VALID_UNTIL = LocalDate.parse("2027-11-09");

  private final MandateRepository mandateRepository = mock(MandateRepository.class);
  private final MandateUsage mandateUsage = mock(MandateUsage.class);

  @Test
  void 유효한_권한이_있으면_registered가_true이고_권한을_돌려준다() {
    given(mandateRepository.findByUserIdAndStatus(USER_ID, MandateStatus.ACTIVE))
        .willReturn(Optional.of(mandate()));
    given(mandateUsage.usedThisMonth(USER_ID, Instant.parse("2026-12-01T00:00:00Z")))
        .willReturn(500_000L);

    MandateResDTO.Me me = service(Instant.parse("2026-12-01T00:00:00Z")).me(USER_ID);

    assertThat(me.registered()).isTrue();
    MandateResDTO.Mandate mandate = me.mandate();
    assertThat(mandate).isNotNull();
    assertThat(mandate.mandateId()).isEqualTo(7L);
    assertThat(mandate.mandateNo()).isEqualTo("TP-M-26111007");
    assertThat(mandate.holderName()).isEqualTo("김여행");
    assertThat(mandate.paymentMethod())
        .isEqualTo(new MandateResDTO.PaymentMethod(3L, "한울카드", "4821"));
    assertThat(mandate.perPaymentLimit()).isEqualTo(2_000_000L);
    assertThat(mandate.monthlyLimit()).isEqualTo(5_000_000L);
    assertThat(mandate.allowFlight()).isTrue();
    assertThat(mandate.allowStay()).isTrue();
    assertThat(mandate.allowExperience()).isFalse();
    assertThat(mandate.termType()).isEqualTo(TermType.ONE_YEAR);
    assertThat(mandate.validFrom()).isEqualTo(LocalDate.parse("2026-11-10"));
    assertThat(mandate.validUntil()).isEqualTo(VALID_UNTIL);
    assertThat(mandate.approvalMode()).isEqualTo(ApprovalMode.AUTO_WITHIN_LIMIT);
    assertThat(mandate.status()).isEqualTo(MandateStatus.ACTIVE);
    assertThat(mandate.signedAt()).isEqualTo(SIGNED_AT);
    assertThat(mandate.revokedAt()).isNull();
    assertThat(mandate.monthlyUsedAmount()).isEqualTo(500_000L);
  }

  @Test
  void 유효기간_마지막_날에는_아직_registered다() {
    given(mandateRepository.findByUserIdAndStatus(USER_ID, MandateStatus.ACTIVE))
        .willReturn(Optional.of(mandate()));

    // KST 2027-11-09 23:59
    MandateResDTO.Me me = service(Instant.parse("2027-11-09T14:59:00Z")).me(USER_ID);

    assertThat(me.registered()).isTrue();
  }

  @Test
  void 유효기간이_지난_ACTIVE_권한은_미등록으로_본다() {
    given(mandateRepository.findByUserIdAndStatus(USER_ID, MandateStatus.ACTIVE))
        .willReturn(Optional.of(mandate()));

    // KST 2027-11-10 00:00
    MandateResDTO.Me me = service(Instant.parse("2027-11-09T15:00:00Z")).me(USER_ID);

    assertThat(me).isEqualTo(MandateResDTO.Me.none());
  }

  @Test
  void ACTIVE_권한이_없으면_registered가_false이고_mandate는_null이다() {
    // 미등록이거나, 폐기 · 만료돼 ACTIVE 행이 없을 때
    given(mandateRepository.findByUserIdAndStatus(USER_ID, MandateStatus.ACTIVE))
        .willReturn(Optional.empty());

    MandateResDTO.Me me = service(Instant.parse("2026-12-01T00:00:00Z")).me(USER_ID);

    assertThat(me.registered()).isFalse();
    assertThat(me.mandate()).isNull();
  }

  @Test
  void 권한_증명서는_등록_응답_필드에_서명_원문을_더하고_기기_이름은_null이다() {
    given(mandateRepository.findByIdAndUserId(7L, USER_ID)).willReturn(Optional.of(mandate()));
    given(mandateUsage.usedThisMonth(USER_ID, Instant.parse("2026-12-01T00:00:00Z")))
        .willReturn(500_000L);

    MandateResDTO.Certificate certificate =
        service(Instant.parse("2026-12-01T00:00:00Z")).certificate(USER_ID, 7L);

    MandateResDTO.Mandate mandate =
        MandateResDTO.Mandate.of(mandate(), LocalDate.parse("2026-12-01"), 500_000);
    assertThat(certificate)
        .isEqualTo(
            MandateResDTO.Certificate.of(mandate, null, "{\"type\":\"trupass.mandate.v1\"}"));
    assertThat(certificate.mandateNo()).isEqualTo("TP-M-26111007");
    assertThat(certificate.status()).isEqualTo(MandateStatus.ACTIVE);
    assertThat(certificate.passkeyDeviceName()).isNull();
    assertThat(certificate.signedPayload()).isEqualTo("{\"type\":\"trupass.mandate.v1\"}");
  }

  @Test
  void 폐기한_권한도_조회되고_REVOKED와_폐기_시각이_보인다() {
    Mandate revoked = mandate();
    Instant revokedAt = Instant.parse("2026-11-20T00:00:00Z");
    revoked.close(LocalDate.parse("2026-11-20"), revokedAt);
    given(mandateRepository.findByIdAndUserId(7L, USER_ID)).willReturn(Optional.of(revoked));

    MandateResDTO.Certificate certificate =
        service(Instant.parse("2026-12-01T00:00:00Z")).certificate(USER_ID, 7L);

    assertThat(certificate.status()).isEqualTo(MandateStatus.REVOKED);
    assertThat(certificate.revokedAt()).isEqualTo(revokedAt);
  }

  @Test
  void 유효기간이_지난_권한도_조회되고_EXPIRED로_보인다() {
    given(mandateRepository.findByIdAndUserId(7L, USER_ID)).willReturn(Optional.of(mandate()));

    // KST 2027-11-10 00:00
    MandateResDTO.Certificate certificate =
        service(Instant.parse("2027-11-09T15:00:00Z")).certificate(USER_ID, 7L);

    assertThat(certificate.status()).isEqualTo(MandateStatus.EXPIRED);
    assertThat(certificate.revokedAt()).isNull();
  }

  @Test
  void 없거나_남의_권한이면_MANDATE404_1이다() {
    // 저장소는 내 것만 찾는다(findByIdAndUserId). 없을 때와 남의 것일 때 모두 비어 있다
    given(mandateRepository.findByIdAndUserId(7L, USER_ID)).willReturn(Optional.empty());

    assertThatThrownBy(
            () -> service(Instant.parse("2026-12-01T00:00:00Z")).certificate(USER_ID, 7L))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(MandateErrorCode.MANDATE_NOT_FOUND));
  }

  private MandateQueryService service(Instant now) {
    return new MandateQueryService(
        mandateRepository, mandateUsage, Clock.fixed(now, ZoneOffset.UTC));
  }

  private static Mandate mandate() {
    Mandate mandate =
        new Mandate(
            USER_ID,
            3L,
            "msr_test",
            new Mandate.Terms(
                "김여행",
                "user@example.com",
                "한울카드",
                "4821",
                2_000_000L,
                5_000_000L,
                true,
                true,
                false,
                TermType.ONE_YEAR,
                LocalDate.parse("2026-11-10"),
                VALID_UNTIL,
                ApprovalMode.AUTO_WITHIN_LIMIT),
            new Mandate.Signature(
                "{\"type\":\"trupass.mandate.v1\"}",
                "{\"id\":\"cred-1\"}",
                11L,
                null,
                "file:///audit/mandates.jsonl#1",
                "a".repeat(64),
                SIGNED_AT));
    ReflectionTestUtils.setField(mandate, "id", 7L);
    return mandate;
  }
}
