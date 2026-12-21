package com.trupass.core.domain.traveler.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class TravelerReqDTOTest {
  private static final Validator VALIDATOR =
      Validation.buildDefaultValidatorFactory().getValidator();

  @Test
  void 영문_이름과_국가_코드는_공백을_정리하고_대문자로_바꾼다() {
    var request =
        create(" 홍길동 ", "  hong ", " gil   dong ", " kr ", passport(" m12345678 ", " kr "));

    assertThat(violations(request)).isEmpty();
    assertThat(request.nameKo()).isEqualTo("홍길동");
    assertThat(request.familyName()).isEqualTo("HONG");
    assertThat(request.givenName()).isEqualTo("GIL DONG");
    assertThat(request.nationality()).isEqualTo("KR");
    assertThat(request.passport().number()).isEqualTo("M12345678");
    assertThat(request.passport().issuingCountry()).isEqualTo("KR");
  }

  @Test
  void 한글_이름이_비어_있으면_보내지_않은_것으로_본다() {
    assertThat(create("   ", "HONG", "GILDONG", "KR", null).nameKo()).isNull();
    assertThat(create(null, "HONG", "GILDONG", "KR", null).nameKo()).isNull();
  }

  @Test
  void 하이픈과_공백이_든_영문_이름은_통과한다() {
    assertThat(violations(create(null, "KIM-LEE", "MARY ANN", "US", null))).isEmpty();
  }

  @Test
  void 영문이_아닌_이름은_거절한다() {
    assertThat(violations(create(null, "홍", "GILDONG", "KR", null))).containsExactly("familyName");
    assertThat(violations(create(null, "HONG", "GIL.DONG", "KR", null)))
        .containsExactly("givenName");
    assertThat(violations(create(null, "HONG", "GIL-", "KR", null))).containsExactly("givenName");
    assertThat(violations(create(null, "A".repeat(41), "GILDONG", "KR", null)))
        .containsExactly("familyName");
  }

  @Test
  void 모양만_맞고_없는_국가_코드는_거절한다() {
    assertThat(violations(create(null, "HONG", "GILDONG", "ZZ", null)))
        .containsExactly("nationality");
    assertThat(violations(create(null, "HONG", "GILDONG", "KR", passport("M12345678", "zz"))))
        .containsExactly("passport.issuingCountry");
    assertThat(violations(create(null, "HONG", "GILDONG", " jp ", passport("M12345678", "us"))))
        .isEmpty();
  }

  @Test
  void 국가_코드는_두_글자여야_한다() {
    assertThat(violations(create(null, "HONG", "GILDONG", "KOR", null)))
        .containsExactly("nationality");
    assertThat(violations(create(null, "HONG", "GILDONG", "KR", passport("M12345678", "K1"))))
        .containsExactly("passport.issuingCountry");
  }

  @Test
  void 한글_이름에_제어_문자를_쓸_수_없다() {
    assertThat(violations(create("홍\n길동", "HONG", "GILDONG", "KR", null)))
        .containsExactly("nameKo");
    assertThat(violations(create("가".repeat(21), "HONG", "GILDONG", "KR", null)))
        .containsExactly("nameKo");
  }

  @Test
  void 여권번호는_영문_숫자_6에서_20자다() {
    assertThat(violations(create(null, "HONG", "GILDONG", "KR", passport("M1234", "KR"))))
        .containsExactly("passport.number");
    assertThat(violations(create(null, "HONG", "GILDONG", "KR", passport("M123-4567", "KR"))))
        .containsExactly("passport.number");
    assertThat(violations(create(null, "HONG", "GILDONG", "KR", passport("A".repeat(21), "KR"))))
        .containsExactly("passport.number");
  }

  @Test
  void 필수값이_없으면_거절한다() {
    var empty = new TravelerReqDTO.CreateTraveler(null, null, null, null, null, null, null, null);

    assertThat(violations(empty))
        .containsExactlyInAnyOrder("familyName", "givenName", "birthDate", "gender", "nationality");
  }

  @Test
  void 여권의_세_칸은_모두_있어야_한다() {
    var passport = new TravelerReqDTO.TravelerPassport(null, null, null);

    assertThat(VALIDATOR.validate(passport).stream().map(v -> v.getPropertyPath().toString()))
        .containsExactlyInAnyOrder("number", "expiresOn", "issuingCountry");
  }

  @Test
  void 수정_요청도_같은_규칙으로_정리하고_검사한다() {
    var update =
        new TravelerReqDTO.UpdateTraveler(
            true, null, " kim ", "min su", LocalDate.of(1993, 7, 9), TravelerGender.MALE, "kr");

    assertThat(VALIDATOR.validate(update)).isEmpty();
    assertThat(update.familyName()).isEqualTo("KIM");
    assertThat(update.givenName()).isEqualTo("MIN SU");
    assertThat(update.toProfile().self()).isTrue();
  }

  @Test
  void 본인_여부를_보내지_않으면_본인이_아니다() {
    assertThat(create(null, "HONG", "GILDONG", "KR", null).toProfile().self()).isFalse();
  }

  @Test
  void 여권_요청을_문자열로_바꿔도_번호가_드러나지_않는다() {
    assertThat(passport("M12345678", "KR").toString())
        .doesNotContain("M12345678")
        .contains("*****5678");
  }

  private static TravelerReqDTO.CreateTraveler create(
      String nameKo,
      String familyName,
      String givenName,
      String nationality,
      TravelerReqDTO.TravelerPassport passport) {
    return new TravelerReqDTO.CreateTraveler(
        null,
        nameKo,
        familyName,
        givenName,
        LocalDate.of(1994, 3, 22),
        TravelerGender.FEMALE,
        nationality,
        passport);
  }

  private static TravelerReqDTO.TravelerPassport passport(String number, String issuingCountry) {
    return new TravelerReqDTO.TravelerPassport(number, LocalDate.of(2032, 5, 31), issuingCountry);
  }

  private static Set<String> violations(TravelerReqDTO.CreateTraveler request) {
    Set<ConstraintViolation<TravelerReqDTO.CreateTraveler>> found = VALIDATOR.validate(request);
    return found.stream()
        .map(v -> v.getPropertyPath().toString())
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }
}
