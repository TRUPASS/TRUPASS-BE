package com.trupass.core.domain.traveler.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class TravelerTest {
  private static final Instant CREATED = Instant.parse("2026-12-20T00:00:00Z");
  private static final Instant LATER = Instant.parse("2026-12-21T00:00:00Z");

  @Test
  void 여권번호는_끝_4자리만_남기고_가린다() {
    assertThat(Traveler.mask("M12345678")).isEqualTo("*****5678");
    assertThat(Traveler.mask("AB1234")).isEqualTo("**1234");
    assertThat(Traveler.mask("1234")).isEqualTo("****");
  }

  @Test
  void 여권을_넣으면_가린_번호를_주고_지우면_세_칸이_모두_빈다() {
    Traveler traveler = new Traveler(1L, profile(), CREATED);
    assertThat(traveler.hasPassport()).isFalse();
    assertThat(traveler.maskedPassportNumber()).isNull();

    traveler.updatePassport(
        new Traveler.Passport("M12345678", LocalDate.of(2032, 5, 31), "KR"), LATER);

    assertThat(traveler.hasPassport()).isTrue();
    assertThat(traveler.maskedPassportNumber()).isEqualTo("*****5678");
    assertThat(traveler.getPassportExpiresOn()).isEqualTo(LocalDate.of(2032, 5, 31));
    assertThat(traveler.getUpdatedAt()).isEqualTo(LATER);

    traveler.clearPassport(LATER.plusSeconds(1));

    assertThat(traveler.hasPassport()).isFalse();
    assertThat(traveler.getPassportExpiresOn()).isNull();
    assertThat(traveler.getPassportIssuingCountry()).isNull();
  }

  @Test
  void 여권이_없을_때_지워도_수정_시각은_그대로다() {
    Traveler traveler = new Traveler(1L, profile(), CREATED);

    traveler.clearPassport(LATER);

    assertThat(traveler.getUpdatedAt()).isEqualTo(CREATED);
  }

  @Test
  void 기본_정보를_고쳐도_여권은_그대로다() {
    Traveler traveler = new Traveler(1L, profile(), CREATED);
    traveler.updatePassport(
        new Traveler.Passport("M12345678", LocalDate.of(2032, 5, 31), "KR"), CREATED);

    traveler.updateProfile(
        new Traveler.Profile(
            false, null, "KIM", "MINSU", LocalDate.of(1993, 7, 9), TravelerGender.MALE, "KR"),
        LATER);

    assertThat(traveler.isSelf()).isFalse();
    assertThat(traveler.getFamilyName()).isEqualTo("KIM");
    assertThat(traveler.getNameKo()).isNull();
    assertThat(traveler.hasPassport()).isTrue();
    assertThat(traveler.getUpdatedAt()).isEqualTo(LATER);
  }

  @Test
  void 여권_값을_문자열로_바꿔도_번호가_드러나지_않는다() {
    var passport = new Traveler.Passport("M12345678", LocalDate.of(2032, 5, 31), "KR");

    assertThat(passport.toString()).doesNotContain("M12345678").contains("*****5678");
  }

  private static Traveler.Profile profile() {
    return new Traveler.Profile(
        true, "홍길동", "HONG", "GILDONG", LocalDate.of(1994, 3, 22), TravelerGender.FEMALE, "KR");
  }
}
