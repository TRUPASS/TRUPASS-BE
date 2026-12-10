package com.trupass.core.domain.mandate.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.LocalDate;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MandateReqDTOTest {
  private static final Validator VALIDATOR =
      Validation.buildDefaultValidatorFactory().getValidator();

  @Test
  void 명세_예시는_통과한다() {
    assertThat(
            violations(request(2_000_000L, 5_000_000L, true, true, false, TermType.ONE_YEAR, null)))
        .isEmpty();
    assertThat(
            violations(
                request(
                    1L, 1L, false, false, true, TermType.CUSTOM, LocalDate.parse("2027-03-01"))))
        .isEmpty();
  }

  @Test
  void 한도는_0보다_커야_하고_월_한도는_1회_한도_이상이어야_한다() {
    assertThat(violations(request(0L, 5_000_000L, true, true, false, TermType.ONE_YEAR, null)))
        .containsExactly("perPaymentLimit");
    assertThat(violations(request(2_000_000L, -1L, true, true, false, TermType.ONE_YEAR, null)))
        .contains("monthlyLimit");
    assertThat(
            violations(request(2_000_000L, 1_999_999L, true, true, false, TermType.ONE_YEAR, null)))
        .containsExactly("monthlyLimitAtLeastPerPaymentLimit");
  }

  @Test
  void 허용_항목이_하나도_없으면_거절한다() {
    assertThat(violations(request(1L, 1L, false, false, false, TermType.ONE_YEAR, null)))
        .containsExactly("anyItemAllowed");
  }

  @Test
  void validUntil은_CUSTOM일_때만_보낸다() {
    assertThat(violations(request(1L, 1L, true, false, false, TermType.CUSTOM, null)))
        .containsExactly("validUntilOnlyForCustom");
    assertThat(
            violations(
                request(
                    1L,
                    1L,
                    true,
                    false,
                    false,
                    TermType.SIX_MONTHS,
                    LocalDate.parse("2027-03-01"))))
        .containsExactly("validUntilOnlyForCustom");
  }

  @Test
  void 필수값이_없으면_거절한다() {
    var empty =
        new MandateReqDTO.SigningOptions(null, null, null, null, null, null, null, null, null);

    assertThat(violations(empty))
        .contains(
            "paymentMethodId",
            "perPaymentLimit",
            "monthlyLimit",
            "allowFlight",
            "termType",
            "approvalMode");
  }

  private static MandateReqDTO.SigningOptions request(
      Long perPayment,
      Long monthly,
      boolean flight,
      boolean stay,
      boolean experience,
      TermType termType,
      LocalDate validUntil) {
    return new MandateReqDTO.SigningOptions(
        3L,
        perPayment,
        monthly,
        flight,
        stay,
        experience,
        termType,
        validUntil,
        ApprovalMode.PASSKEY_EVERY_PAYMENT);
  }

  private static Set<String> violations(MandateReqDTO.SigningOptions request) {
    Set<ConstraintViolation<MandateReqDTO.SigningOptions>> found = VALIDATOR.validate(request);
    return found.stream()
        .map(v -> v.getPropertyPath().toString())
        .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
  }
}
