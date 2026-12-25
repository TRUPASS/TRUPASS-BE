package com.trupass.core.domain.mandate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.trupass.core.domain.mandate.entity.Mandate;
import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.domain.mandate.repository.MandateRepository;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 결제 권한 허락: 유효한 권한, 허용 항목, 원화, 1회 한도, 월 한도. */
class MandateAuthorizationServiceTest {
  private static final Long USER = 7L;

  /** 한국 시간 2026-12-01 09:00. */
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

  private static final Set<OfferCategory> FLIGHT_STAY =
      Set.of(OfferCategory.FLIGHT, OfferCategory.STAY);

  private final MandateRepository repository = mock(MandateRepository.class);
  private final MandateAuthorizationService service = new MandateAuthorizationService(repository);
  private final Mandate mandate = mock(Mandate.class);

  @BeforeEach
  void setUp() {
    given(repository.findByUserIdAndStatus(USER, MandateStatus.ACTIVE))
        .willReturn(Optional.of(mandate));
    given(mandate.statusOn(any(LocalDate.class))).willReturn(MandateStatus.ACTIVE);
    given(mandate.getId()).willReturn(11L);
    given(mandate.getPaymentMethodId()).willReturn(22L);
    given(mandate.getApprovalMode()).willReturn(ApprovalMode.AUTO_WITHIN_LIMIT);
    given(mandate.getCardCompany()).willReturn("목업카드");
    given(mandate.getCardLast4()).willReturn("1234");
    given(mandate.getPerPaymentLimit()).willReturn(1_000_000L);
    given(mandate.getMonthlyLimit()).willReturn(2_000_000L);
    given(mandate.isAllowFlight()).willReturn(true);
    given(mandate.isAllowStay()).willReturn(true);
    given(mandate.isAllowExperience()).willReturn(false);
  }

  @Test
  void 한도_안이고_허용한_항목이면_결제_권한과_카드_승인_방식을_돌려준다() {
    MandateAuthorizationService.Grant grant =
        service.authorize(USER, Money.krw(1_000_000), FLIGHT_STAY, 1_000_000, NOW);

    assertThat(grant.mandateId()).isEqualTo(11L);
    assertThat(grant.paymentMethodId()).isEqualTo(22L);
    assertThat(grant.passkeyRequired()).isFalse();
    assertThat(grant.cardLast4()).isEqualTo("1234");
  }

  @Test
  void 결제마다_패스키면_재확인이_필요하다고_알린다() {
    given(mandate.getApprovalMode()).willReturn(ApprovalMode.PASSKEY_EVERY_PAYMENT);

    assertThat(service.authorize(USER, Money.krw(1), FLIGHT_STAY, 0, NOW).passkeyRequired())
        .isTrue();
  }

  @Test
  void 메일로_알린_뒤_자동_결제하는_권한도_직접_결제할_때는_재확인이_필요하다() {
    given(mandate.getApprovalMode()).willReturn(ApprovalMode.AUTO_AFTER_NOTICE);
    given(repository.findByIdAndUserId(11L, USER)).willReturn(Optional.of(mandate));

    assertThat(service.authorize(USER, Money.krw(1), FLIGHT_STAY, 0, NOW).passkeyRequired())
        .isTrue();
    assertThat(service.passkeyRequired(USER, 11L)).isTrue();
  }

  @Test
  void 자동_결제에_동의한_권한만_자동_결제를_허락한다() {
    assertError(
        () -> service.requireAutoAfterNotice(USER, FLIGHT_STAY, NOW),
        MandateErrorCode.AUTO_PAYMENT_NOT_ALLOWED);
    given(mandate.getApprovalMode()).willReturn(ApprovalMode.PASSKEY_EVERY_PAYMENT);
    assertError(
        () -> service.requireAutoAfterNotice(USER, FLIGHT_STAY, NOW),
        MandateErrorCode.AUTO_PAYMENT_NOT_ALLOWED);

    given(mandate.getApprovalMode()).willReturn(ApprovalMode.AUTO_AFTER_NOTICE);
    assertThat(service.requireAutoAfterNotice(USER, FLIGHT_STAY, NOW).paymentMethodId())
        .isEqualTo(22L);

    given(mandate.isAllowStay()).willReturn(false);
    assertError(
        () -> service.requireAutoAfterNotice(USER, FLIGHT_STAY, NOW),
        MandateErrorCode.CATEGORY_NOT_ALLOWED);
    given(repository.findByUserIdAndStatus(USER, MandateStatus.ACTIVE))
        .willReturn(Optional.empty());
    assertError(
        () -> service.requireAutoAfterNotice(USER, FLIGHT_STAY, NOW),
        MandateErrorCode.NO_USABLE_MANDATE);
  }

  @Test
  void 권한이_없거나_유효기간이_지났으면_MANDATE404_2() {
    given(mandate.statusOn(LocalDate.of(2026, 12, 1))).willReturn(MandateStatus.EXPIRED);
    assertError(
        () -> service.authorize(USER, Money.krw(1), FLIGHT_STAY, 0, NOW),
        MandateErrorCode.NO_USABLE_MANDATE);

    given(repository.findByUserIdAndStatus(USER, MandateStatus.ACTIVE))
        .willReturn(Optional.empty());
    assertError(
        () -> service.authorize(USER, Money.krw(1), FLIGHT_STAY, 0, NOW),
        MandateErrorCode.NO_USABLE_MANDATE);
  }

  @Test
  void 허용하지_않은_항목이_있으면_MANDATE422_1() {
    assertError(
        () -> service.authorize(USER, Money.krw(1), Set.of(OfferCategory.EXPERIENCE), 0, NOW),
        MandateErrorCode.CATEGORY_NOT_ALLOWED);
  }

  @Test
  void 원화가_아니면_MANDATE422_4() {
    assertError(
        () -> service.authorize(USER, new Money(1, "USD"), FLIGHT_STAY, 0, NOW),
        MandateErrorCode.CURRENCY_NOT_SUPPORTED);
  }

  @Test
  void 한_번에_1회_한도를_넘으면_MANDATE422_2() {
    assertError(
        () -> service.authorize(USER, Money.krw(1_000_001), FLIGHT_STAY, 0, NOW),
        MandateErrorCode.PER_PAYMENT_LIMIT_EXCEEDED);
  }

  @Test
  void 이번_달_쓴_금액에_더해_월_한도를_넘으면_MANDATE422_3() {
    assertError(
        () -> service.authorize(USER, Money.krw(500_000), FLIGHT_STAY, 1_500_001, NOW),
        MandateErrorCode.MONTHLY_LIMIT_EXCEEDED);
    assertThat(service.authorize(USER, Money.krw(500_000), FLIGHT_STAY, 1_500_000, NOW))
        .as("월 한도와 같으면 허락한다")
        .isNotNull();
  }

  private static void assertError(ThrowingCallable call, BaseErrorCode expected) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }
}
