package com.trupass.core.domain.checkout.entity;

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
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/** 주문에 넣은 여행자 한 사람. 예약할 때 판매자에게 넘길 값을 복사해 둔다(여행자를 고치거나 지워도 주문은 그대로다). 여권번호는 암호화해서 저장한다. */
@Entity
@Table(name = "checkout_travelers")
public class CheckoutTraveler {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "checkout_id", nullable = false)
  private Long checkoutId;

  @Column(nullable = false)
  private int seq;

  /** 복사해 온 여행자. 그 행은 지워질 수 있다. */
  @Column(name = "traveler_id", nullable = false)
  private Long travelerId;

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

  protected CheckoutTraveler() {}

  public CheckoutTraveler(
      Long checkoutId,
      int seq,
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
    this.checkoutId = checkoutId;
    this.seq = seq;
    this.travelerId = travelerId;
    this.nameKo = nameKo;
    this.familyName = familyName;
    this.givenName = givenName;
    this.birthDate = birthDate;
    this.gender = gender;
    this.nationality = nationality;
    this.passportNumber = passportNumber;
    this.passportExpiresOn = passportExpiresOn;
    this.passportIssuingCountry = passportIssuingCountry;
  }

  public Long getId() {
    return id;
  }

  public Long getCheckoutId() {
    return checkoutId;
  }

  public int getSeq() {
    return seq;
  }

  public Long getTravelerId() {
    return travelerId;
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

  /** 여권번호 원문. 판매자에게 넘길 때만 쓴다. */
  public @Nullable String getPassportNumber() {
    return passportNumber;
  }

  public @Nullable LocalDate getPassportExpiresOn() {
    return passportExpiresOn;
  }

  public @Nullable String getPassportIssuingCountry() {
    return passportIssuingCountry;
  }
}
