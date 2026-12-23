package com.trupass.core.domain.traveler.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Locale;
import java.util.Set;

/**
 * ISO 3166-1 alpha-2 국가 코드(대문자 두 글자, 예: KR). 모양만 맞고 없는 코드(예: ZZ)는 거절한다. null은 통과한다(필수는
 * {@code @NotBlank}로 따로 건다).
 */
@Documented
@Constraint(validatedBy = CountryCode.Validator.class)
@Target({
  ElementType.FIELD,
  ElementType.PARAMETER,
  ElementType.METHOD,
  ElementType.RECORD_COMPONENT
})
@Retention(RetentionPolicy.RUNTIME)
public @interface CountryCode {
  String message() default "국가는 두 글자 국가 코드로 보내 주세요(예: KR).";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};

  /** JDK가 아는 ISO 3166-1 alpha-2 코드 목록과 대조한다. */
  class Validator implements ConstraintValidator<CountryCode, String> {
    private static final Set<String> CODES = Set.of(Locale.getISOCountries());

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
      return value == null || CODES.contains(value);
    }
  }
}
