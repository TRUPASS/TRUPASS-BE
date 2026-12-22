package com.trupass.core.domain.traveler.service;

import com.trupass.core.domain.traveler.entity.Traveler;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * 주문(체크아웃)에 넣는 여행자 정보 한 사람. 판매자에게 넘길 원문이라 여권번호를 가린 채가 아니다. 주문 쪽에서 암호화해 보관하고, 로그에는 {@link
 * #toString}(여권번호를 가린다)만 남긴다.
 */
public record TravelerSnapshot(
    Long travelerId,
    @Nullable String nameKo,
    String familyName,
    String givenName,
    LocalDate birthDate,
    TravelerGender gender,
    String nationality,
    @Nullable String passportNumber,
    @Nullable LocalDate passportExpiresOn,
    @Nullable String passportIssuingCountry) {

  static TravelerSnapshot of(Traveler t) {
    return new TravelerSnapshot(
        t.getId(),
        t.getNameKo(),
        t.getFamilyName(),
        t.getGivenName(),
        t.getBirthDate(),
        t.getGender(),
        t.getNationality(),
        t.getPassportNumber(),
        t.getPassportExpiresOn(),
        t.getPassportIssuingCountry());
  }

  public boolean hasPassport() {
    return passportNumber != null;
  }

  /** 로그 · 예외 메시지에 여권번호가 남지 않게 가린다. */
  @Override
  public String toString() {
    return "TravelerSnapshot[travelerId="
        + travelerId
        + ", familyName="
        + familyName
        + ", givenName="
        + givenName
        + ", passport="
        + (passportNumber == null ? null : Traveler.mask(passportNumber))
        + "]";
  }
}
