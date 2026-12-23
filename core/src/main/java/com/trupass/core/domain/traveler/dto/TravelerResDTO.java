package com.trupass.core.domain.traveler.dto;

import com.trupass.core.domain.traveler.entity.Traveler;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class TravelerResDTO {
  private TravelerResDTO() {}

  /** 여행자 한 명. 여권번호는 끝 4자리만 보인다. */
  public record TravelerInfo(
      Long travelerId,
      @Schema(description = "회원 본인인지") boolean self,
      @Schema(description = "한글 이름. 없으면 null", nullable = true) @Nullable String nameKo,
      @Schema(description = "영문 성(대문자)") String familyName,
      @Schema(description = "영문 이름(대문자)") String givenName,
      LocalDate birthDate,
      TravelerGender gender,
      @Schema(description = "국적. 두 글자 국가 코드") String nationality,
      @Schema(description = "여권 정보. 등록하지 않았으면 null(화면의 \"여권 정보 입력됨\"은 null이 아닐 때)", nullable = true)
          @Nullable PassportInfo passport,
      Instant createdAt,
      Instant updatedAt) {

    public static TravelerInfo of(Traveler traveler) {
      PassportInfo passport =
          traveler.hasPassport()
              ? new PassportInfo(
                  traveler.maskedPassportNumber(),
                  traveler.getPassportExpiresOn(),
                  traveler.getPassportIssuingCountry())
              : null;
      return new TravelerInfo(
          traveler.getId(),
          traveler.isSelf(),
          traveler.getNameKo(),
          traveler.getFamilyName(),
          traveler.getGivenName(),
          traveler.getBirthDate(),
          traveler.getGender(),
          traveler.getNationality(),
          passport,
          traveler.getCreatedAt(),
          traveler.getUpdatedAt());
    }
  }

  /** 등록한 여권 정보. 번호 전체는 주지 않는다. */
  public record PassportInfo(
      @Schema(description = "끝 4자리만 남기고 가린 여권번호", example = "*****5678") String numberMasked,
      LocalDate expiresOn,
      @Schema(description = "발급 국가. 두 글자 국가 코드") String issuingCountry) {}

  /**
   * {@code GET /travelers}.
   *
   * @param travelers 본인이 맨 앞이고 나머지는 등록 순. 없으면 빈 배열.
   */
  public record Travelers(
      @Schema(description = "등록할 수 있는 최대 인원. 다 채우면 [추가] 버튼을 막는다") int maxCount,
      List<TravelerInfo> travelers) {}
}
