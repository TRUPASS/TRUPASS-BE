package com.trupass.core.domain.traveler.dto;

import com.trupass.core.domain.traveler.entity.Traveler;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * 여행자 요청. 검증에 실패하면 {@code COMMON400_1}이고 {@code result}에 {@code {칸: 메시지}}가 담긴다.
 *
 * <p>영문 이름 · 여권번호 · 국가 코드는 앞뒤 공백을 지우고 대문자로 바꾼 뒤 검사한다. 영문 이름 안의 연속 공백은 하나로 줄인다.
 */
public final class TravelerReqDTO {
  private TravelerReqDTO() {}

  private static final String ENGLISH_NAME = "[A-Z]+([ -][A-Z]+)*";
  private static final String COUNTRY = "[A-Z]{2}";
  private static final String NO_CONTROL = "[^\\x00-\\x1F\\x7F]*";

  private static final String FAMILY_NAME_MESSAGE = "영문 성은 여권에 적힌 대로 영문 · 공백 · 하이픈으로 입력해 주세요.";
  private static final String GIVEN_NAME_MESSAGE = "영문 이름은 여권에 적힌 대로 영문 · 공백 · 하이픈으로 입력해 주세요.";
  private static final String COUNTRY_MESSAGE = "국가는 두 글자 국가 코드로 보내 주세요(예: KR).";

  /**
   * {@code POST /travelers}. 기본 정보와, 있으면 여권 정보를 함께 보낸다.
   *
   * @param passport 여권 정보. 국내선만 탈 여행자는 비워 둘 수 있고, 나중에 {@code PUT /travelers/{id}/passport}로 넣는다.
   */
  @Schema(description = "여행자 등록")
  public record CreateTraveler(
      @Schema(description = "회원 본인인지. 한 명만 본인일 수 있다. 보내지 않으면 false", example = "true")
          @Nullable Boolean self,
      @Schema(description = "한글 이름(선택). 화면 표시용", example = "홍길동", nullable = true)
          @Size(max = 20, message = "한글 이름은 20자 이하로 입력해 주세요.")
          @Pattern(regexp = NO_CONTROL, message = "한글 이름에 줄바꿈 같은 제어 문자는 쓸 수 없습니다.")
          @Nullable String nameKo,
      @Schema(description = "영문 성(여권의 Surname). 대문자로 바꿔 저장한다", example = "HONG")
          @NotBlank(message = "영문 성을 입력해 주세요.")
          @Size(max = 40, message = "영문 성은 40자 이하로 입력해 주세요.")
          @Pattern(regexp = ENGLISH_NAME, message = FAMILY_NAME_MESSAGE)
          String familyName,
      @Schema(description = "영문 이름(여권의 Given names). 대문자로 바꿔 저장한다", example = "GILDONG")
          @NotBlank(message = "영문 이름을 입력해 주세요.")
          @Size(max = 40, message = "영문 이름은 40자 이하로 입력해 주세요.")
          @Pattern(regexp = ENGLISH_NAME, message = GIVEN_NAME_MESSAGE)
          String givenName,
      @Schema(description = "생년월일. 1900-01-01부터 오늘까지", example = "1994-03-22")
          @NotNull(message = "생년월일을 입력해 주세요.")
          LocalDate birthDate,
      @Schema(description = "여권의 성별") @NotNull(message = "성별을 골라 주세요.") TravelerGender gender,
      @Schema(description = "국적. 두 글자 국가 코드(ISO 3166-1 alpha-2)", example = "KR")
          @NotBlank(message = "국적을 골라 주세요.")
          @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE)
          String nationality,
      @Schema(description = "여권 정보(선택)", nullable = true) @Valid
          @Nullable TravelerPassport passport) {

    public CreateTraveler {
      nameKo = normalizeNameKo(nameKo);
      familyName = normalizeEnglishName(familyName);
      givenName = normalizeEnglishName(givenName);
      nationality = normalizeCode(nationality);
    }

    public Traveler.Profile toProfile() {
      return new Traveler.Profile(
          Boolean.TRUE.equals(self), nameKo, familyName, givenName, birthDate, gender, nationality);
    }
  }

  /** {@code PUT /travelers/{travelerId}}. 기본 정보 전체를 다시 보낸다. 여권 정보는 바뀌지 않는다. */
  @Schema(description = "여행자 기본 정보 수정")
  public record UpdateTraveler(
      @Schema(description = "회원 본인인지. 한 명만 본인일 수 있다. 보내지 않으면 false", example = "true")
          @Nullable Boolean self,
      @Schema(description = "한글 이름(선택). 화면 표시용", example = "홍길동", nullable = true)
          @Size(max = 20, message = "한글 이름은 20자 이하로 입력해 주세요.")
          @Pattern(regexp = NO_CONTROL, message = "한글 이름에 줄바꿈 같은 제어 문자는 쓸 수 없습니다.")
          @Nullable String nameKo,
      @Schema(description = "영문 성(여권의 Surname). 대문자로 바꿔 저장한다", example = "HONG")
          @NotBlank(message = "영문 성을 입력해 주세요.")
          @Size(max = 40, message = "영문 성은 40자 이하로 입력해 주세요.")
          @Pattern(regexp = ENGLISH_NAME, message = FAMILY_NAME_MESSAGE)
          String familyName,
      @Schema(description = "영문 이름(여권의 Given names). 대문자로 바꿔 저장한다", example = "GILDONG")
          @NotBlank(message = "영문 이름을 입력해 주세요.")
          @Size(max = 40, message = "영문 이름은 40자 이하로 입력해 주세요.")
          @Pattern(regexp = ENGLISH_NAME, message = GIVEN_NAME_MESSAGE)
          String givenName,
      @Schema(description = "생년월일. 1900-01-01부터 오늘까지", example = "1994-03-22")
          @NotNull(message = "생년월일을 입력해 주세요.")
          LocalDate birthDate,
      @Schema(description = "여권의 성별") @NotNull(message = "성별을 골라 주세요.") TravelerGender gender,
      @Schema(description = "국적. 두 글자 국가 코드(ISO 3166-1 alpha-2)", example = "KR")
          @NotBlank(message = "국적을 골라 주세요.")
          @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE)
          String nationality) {

    public UpdateTraveler {
      nameKo = normalizeNameKo(nameKo);
      familyName = normalizeEnglishName(familyName);
      givenName = normalizeEnglishName(givenName);
      nationality = normalizeCode(nationality);
    }

    public Traveler.Profile toProfile() {
      return new Traveler.Profile(
          Boolean.TRUE.equals(self), nameKo, familyName, givenName, birthDate, gender, nationality);
    }
  }

  /** 여권 정보. 등록할 때와 {@code PUT /travelers/{travelerId}/passport}에 쓴다. */
  @Schema(description = "여권 정보")
  public record TravelerPassport(
      @Schema(description = "여권번호. 영문 · 숫자 6~20자. 대문자로 바꿔 암호화해 저장한다", example = "M12345678")
          @NotBlank(message = "여권번호를 입력해 주세요.")
          @Pattern(regexp = "[A-Z0-9]{6,20}", message = "여권번호는 영문 · 숫자 6~20자로 입력해 주세요.")
          String number,
      @Schema(description = "여권 만료일. 오늘 이후여야 한다", example = "2032-05-31")
          @NotNull(message = "여권 만료일을 입력해 주세요.")
          LocalDate expiresOn,
      @Schema(description = "발급 국가. 두 글자 국가 코드", example = "KR")
          @NotBlank(message = "여권 발급 국가를 골라 주세요.")
          @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE)
          String issuingCountry) {

    public TravelerPassport {
      number = normalizeCode(number);
      issuingCountry = normalizeCode(issuingCountry);
    }

    public Traveler.Passport toPassport() {
      return new Traveler.Passport(number, expiresOn, issuingCountry);
    }

    /** 로그 · 예외 메시지에 여권번호가 남지 않게 가린다. */
    @Override
    public String toString() {
      return toPassport().toString();
    }
  }

  /** 앞뒤 공백을 지운다. 비어 있으면 null(보내지 않은 것으로 본다). */
  private static @Nullable String normalizeNameKo(@Nullable String value) {
    if (value == null) {
      return null;
    }
    String stripped = value.strip();
    return stripped.isEmpty() ? null : stripped;
  }

  /** 앞뒤 공백을 지우고, 안의 연속 공백을 하나로 줄이고, 대문자로 바꾼다. */
  private static @Nullable String normalizeEnglishName(@Nullable String value) {
    return value == null ? null : value.strip().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
  }

  /** 앞뒤 공백을 지우고 대문자로 바꾼다(여권번호, 국가 코드). */
  private static @Nullable String normalizeCode(@Nullable String value) {
    return value == null ? null : value.strip().toUpperCase(Locale.ROOT);
  }
}
