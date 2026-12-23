package com.trupass.core.domain.traveler.entity;

import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import com.trupass.core.global.common.crypto.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import org.hibernate.annotations.DynamicUpdate;
import org.jspecify.annotations.Nullable;

/**
 * 예약할 때 판매자에게 넘기는 탑승객 · 투숙객 정보. 회원이 본인과 동반자를 미리 등록해 두고 결제 확인 화면에서 고른다.
 *
 * <p>여권번호는 DB에 암호화해서 넣고 응답에는 끝 4자리만 보인다. 여권 세 칸(번호 · 만료일 · 발급 국가)은 함께 있거나 함께 비어 있다. 주문은 예약할 때의 값을
 * 복사해 두므로 이 행을 지워도 지난 주문은 영향이 없다.
 *
 * <p>{@code @DynamicUpdate}로 바뀐 열만 UPDATE한다. 기본 정보 수정과 여권 변경이 동시에 오면, 읽은 때의 여권 값으로 전체 열을 다시 써서 먼저
 * 커밋된 여권 변경을 되돌리는 일을 막는다.
 */
@Entity
@Table(name = "travelers")
@DynamicUpdate
public class Traveler {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  /** 회원 본인인지. 한 회원에 하나만 둘 수 있다. */
  @Column(name = "is_self", nullable = false)
  private boolean self;

  @Column(name = "name_ko", length = 20)
  private @Nullable String nameKo;

  @Column(name = "family_name", nullable = false, length = 40)
  private String familyName;

  @Column(name = "given_name", nullable = false, length = 40)
  private String givenName;

  @Column(name = "birth_date", nullable = false)
  private LocalDate birthDate;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private TravelerGender gender;

  @Column(nullable = false, length = 2)
  private String nationality;

  @Convert(converter = EncryptedStringConverter.class)
  @Column(name = "passport_number", length = 512)
  private @Nullable String passportNumber;

  @Column(name = "passport_expires_on")
  private @Nullable LocalDate passportExpiresOn;

  @Column(name = "passport_issuing_country", length = 2)
  private @Nullable String passportIssuingCountry;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected Traveler() {}

  public Traveler(Long userId, Profile profile, Instant now) {
    this.userId = userId;
    applyProfile(profile);
    this.createdAt = now;
    this.updatedAt = now;
  }

  /** 기본 정보(본인 여부 · 이름 · 생년월일 · 성별 · 국적)를 바꾼다. 여권 정보는 그대로 둔다. */
  public void updateProfile(Profile profile, Instant now) {
    applyProfile(profile);
    this.updatedAt = now;
  }

  /** 여권 정보를 넣거나 바꾼다. */
  public void updatePassport(Passport passport, Instant now) {
    this.passportNumber = passport.number();
    this.passportExpiresOn = passport.expiresOn();
    this.passportIssuingCountry = passport.issuingCountry();
    this.updatedAt = now;
  }

  /** 여권 정보를 지운다. 이미 없으면 그대로 둔다. */
  public void clearPassport(Instant now) {
    if (!hasPassport()) {
      return;
    }
    this.passportNumber = null;
    this.passportExpiresOn = null;
    this.passportIssuingCountry = null;
    this.updatedAt = now;
  }

  public boolean hasPassport() {
    return passportNumber != null;
  }

  /** 화면에 보일 여권번호. 끝 4자리만 남기고 가린다. 여권이 없으면 null. */
  public @Nullable String maskedPassportNumber() {
    return passportNumber == null ? null : mask(passportNumber);
  }

  /** 끝 4자리만 남기고 {@code *}로 가린다. 4자리 이하면 모두 가린다. */
  public static String mask(String value) {
    int visible = value.length() > 4 ? 4 : 0;
    return "*".repeat(value.length() - visible) + value.substring(value.length() - visible);
  }

  private void applyProfile(Profile profile) {
    this.self = profile.self();
    this.nameKo = profile.nameKo();
    this.familyName = profile.familyName();
    this.givenName = profile.givenName();
    this.birthDate = profile.birthDate();
    this.gender = profile.gender();
    this.nationality = profile.nationality();
  }

  public Long getId() {
    return id;
  }

  public Long getUserId() {
    return userId;
  }

  public boolean isSelf() {
    return self;
  }

  public @Nullable String getNameKo() {
    return nameKo;
  }

  public String getFamilyName() {
    return familyName;
  }

  public String getGivenName() {
    return givenName;
  }

  public LocalDate getBirthDate() {
    return birthDate;
  }

  public TravelerGender getGender() {
    return gender;
  }

  public String getNationality() {
    return nationality;
  }

  /** 여권번호 원문. 판매자에게 넘길 때(주문)만 쓴다. 로그 · 응답에는 {@link #maskedPassportNumber}를 쓴다. */
  public @Nullable String getPassportNumber() {
    return passportNumber;
  }

  public @Nullable LocalDate getPassportExpiresOn() {
    return passportExpiresOn;
  }

  public @Nullable String getPassportIssuingCountry() {
    return passportIssuingCountry;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  /** 기본 정보. 검증을 마친 값이다(영문 이름 대문자, 국가 코드 대문자). */
  public record Profile(
      boolean self,
      @Nullable String nameKo,
      String familyName,
      String givenName,
      LocalDate birthDate,
      TravelerGender gender,
      String nationality) {}

  /** 여권 정보. 검증을 마친 값이다(번호 · 국가 코드 대문자). */
  public record Passport(String number, LocalDate expiresOn, String issuingCountry) {

    /** 로그 · 예외 메시지에 여권번호가 남지 않게 가린다. */
    @Override
    public String toString() {
      return "Passport[number="
          + mask(number)
          + ", expiresOn="
          + expiresOn
          + ", issuingCountry="
          + issuingCountry
          + "]";
    }
  }
}
