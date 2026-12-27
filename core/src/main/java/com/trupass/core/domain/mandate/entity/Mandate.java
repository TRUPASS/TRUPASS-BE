package com.trupass.core.domain.mandate.entity;

import com.trupass.core.domain.mandate.entity.enums.ApprovalMode;
import com.trupass.core.domain.mandate.entity.enums.MandateStatus;
import com.trupass.core.domain.mandate.entity.enums.TermType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.jspecify.annotations.Nullable;

/**
 * 결제 권한. 사용자가 패스키로 서명한 권한 증명서 내용을 그때 값 그대로 둔다. 카드 정보나 회원 이름이 나중에 바뀌어도 서명한 내용은 바뀌지 않는다.
 *
 * <p>사용자마다 ACTIVE 권한은 하나다(부분 unique 인덱스). 유효기간이 지나도 행의 상태는 ACTIVE로 남을 수 있어서, 화면에 보여줄 상태는 {@link
 * #statusOn(LocalDate)}로 구한다.
 */
@Entity
@Table(name = "mandates")
public class Mandate {
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter NO_DATE = DateTimeFormatter.ofPattern("yyMMdd");

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "payment_method_id", nullable = false)
  private Long paymentMethodId;

  @Column(name = "signing_request_id", nullable = false, length = 64)
  private String signingRequestId;

  @Column(name = "holder_name", nullable = false)
  private String holderName;

  @Column(name = "holder_email", nullable = false, length = 320)
  private String holderEmail;

  @Column(name = "card_company", nullable = false, length = 64)
  private String cardCompany;

  @Column(name = "card_last4", nullable = false, length = 4)
  private String cardLast4;

  @Column(name = "per_payment_limit", nullable = false)
  private long perPaymentLimit;

  @Column(name = "monthly_limit", nullable = false)
  private long monthlyLimit;

  @Column(name = "allow_flight", nullable = false)
  private boolean allowFlight;

  @Column(name = "allow_stay", nullable = false)
  private boolean allowStay;

  @Column(name = "allow_experience", nullable = false)
  private boolean allowExperience;

  @Enumerated(EnumType.STRING)
  @Column(name = "term_type", nullable = false, length = 16)
  private TermType termType;

  @Column(name = "valid_from", nullable = false)
  private LocalDate validFrom;

  @Column(name = "valid_until", nullable = false)
  private LocalDate validUntil;

  @Enumerated(EnumType.STRING)
  @Column(name = "approval_mode", nullable = false, length = 32)
  private ApprovalMode approvalMode;

  /** 서명 원문. challenge는 이 원문의 SHA-256이다. */
  @Column(name = "signed_payload", nullable = false, columnDefinition = "TEXT")
  private String signedPayload;

  /** 패스키 서명 값(credential JSON). */
  @Column(nullable = false, columnDefinition = "TEXT")
  private String assertion;

  /** 서명에 쓴 패스키. 패스키를 지워도 기록으로 남는다. */
  @Column(name = "passkey_id", nullable = false)
  private Long passkeyId;

  /** 서명에 쓴 패스키를 등록한 기기 이름. 패스키를 지워도 증명서에 남도록 서명할 때 복사한다. 모르면 null. */
  @Column(name = "passkey_device_name", length = 100)
  private @Nullable String passkeyDeviceName;

  @Column(name = "audit_location", nullable = false, length = 512)
  private String auditLocation;

  @Column(name = "audit_sha256", nullable = false, length = 64)
  private String auditSha256;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private MandateStatus status;

  @Column(name = "signed_at", nullable = false)
  private Instant signedAt;

  @Column(name = "revoked_at")
  private Instant revokedAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected Mandate() {}

  /** 서명한 권한 증명서 내용. */
  public record Terms(
      String holderName,
      String holderEmail,
      String cardCompany,
      String cardLast4,
      long perPaymentLimit,
      long monthlyLimit,
      boolean allowFlight,
      boolean allowStay,
      boolean allowExperience,
      TermType termType,
      LocalDate validFrom,
      LocalDate validUntil,
      ApprovalMode approvalMode) {}

  /** 서명과 그 보관 기록. */
  public record Signature(
      String signedPayload,
      String assertion,
      Long passkeyId,
      @Nullable String passkeyDeviceName,
      String auditLocation,
      String auditSha256,
      Instant signedAt) {}

  /** ACTIVE 상태로 만든다. */
  public Mandate(
      Long userId,
      Long paymentMethodId,
      String signingRequestId,
      Terms terms,
      Signature signature) {
    this.userId = userId;
    this.paymentMethodId = paymentMethodId;
    this.signingRequestId = signingRequestId;
    this.holderName = terms.holderName();
    this.holderEmail = terms.holderEmail();
    this.cardCompany = terms.cardCompany();
    this.cardLast4 = terms.cardLast4();
    this.perPaymentLimit = terms.perPaymentLimit();
    this.monthlyLimit = terms.monthlyLimit();
    this.allowFlight = terms.allowFlight();
    this.allowStay = terms.allowStay();
    this.allowExperience = terms.allowExperience();
    this.termType = terms.termType();
    this.validFrom = terms.validFrom();
    this.validUntil = terms.validUntil();
    this.approvalMode = terms.approvalMode();
    this.signedPayload = signature.signedPayload();
    this.assertion = signature.assertion();
    this.passkeyId = signature.passkeyId();
    this.passkeyDeviceName = signature.passkeyDeviceName();
    this.auditLocation = signature.auditLocation();
    this.auditSha256 = signature.auditSha256();
    this.signedAt = signature.signedAt();
    this.status = MandateStatus.ACTIVE;
    this.createdAt = signature.signedAt();
    this.updatedAt = signature.signedAt();
  }

  /**
   * 사용을 끝낸다. 유효기간이 이미 지났으면 EXPIRED, 아니면 REVOKED로 바꾼다. ACTIVE가 아니면 그대로 둔다.
   *
   * @param today 한국 날짜
   */
  public void close(LocalDate today, Instant now) {
    if (status != MandateStatus.ACTIVE) {
      return;
    }
    if (isPastValidity(today)) {
      this.status = MandateStatus.EXPIRED;
    } else {
      this.status = MandateStatus.REVOKED;
      this.revokedAt = now;
    }
    this.updatedAt = now;
  }

  /**
   * 그 날짜 기준으로 보여줄 상태. 행이 ACTIVE여도 유효기간이 지났으면 EXPIRED다.
   *
   * @param today 한국 날짜
   */
  public MandateStatus statusOn(LocalDate today) {
    if (status == MandateStatus.ACTIVE && isPastValidity(today)) {
      return MandateStatus.EXPIRED;
    }
    return status;
  }

  /** 화면에 보여줄 권한 번호. {@code TP-M-}{서명한 한국 날짜 yyMMdd}{id, 두 자리 이상}. */
  public String mandateNo() {
    return "TP-M-" + NO_DATE.format(signedAt.atZone(SEOUL)) + String.format("%02d", id);
  }

  private boolean isPastValidity(LocalDate today) {
    return today.isAfter(validUntil);
  }

  public Long getId() {
    return id;
  }

  public Long getUserId() {
    return userId;
  }

  public Long getPaymentMethodId() {
    return paymentMethodId;
  }

  public String getSigningRequestId() {
    return signingRequestId;
  }

  public String getHolderName() {
    return holderName;
  }

  public String getHolderEmail() {
    return holderEmail;
  }

  public String getCardCompany() {
    return cardCompany;
  }

  public String getCardLast4() {
    return cardLast4;
  }

  public long getPerPaymentLimit() {
    return perPaymentLimit;
  }

  public long getMonthlyLimit() {
    return monthlyLimit;
  }

  public boolean isAllowFlight() {
    return allowFlight;
  }

  public boolean isAllowStay() {
    return allowStay;
  }

  public boolean isAllowExperience() {
    return allowExperience;
  }

  public TermType getTermType() {
    return termType;
  }

  public LocalDate getValidFrom() {
    return validFrom;
  }

  public LocalDate getValidUntil() {
    return validUntil;
  }

  public ApprovalMode getApprovalMode() {
    return approvalMode;
  }

  public String getSignedPayload() {
    return signedPayload;
  }

  public String getAssertion() {
    return assertion;
  }

  public Long getPasskeyId() {
    return passkeyId;
  }

  public @Nullable String getPasskeyDeviceName() {
    return passkeyDeviceName;
  }

  public String getAuditLocation() {
    return auditLocation;
  }

  public String getAuditSha256() {
    return auditSha256;
  }

  public MandateStatus getStatus() {
    return status;
  }

  public Instant getSignedAt() {
    return signedAt;
  }

  public Instant getRevokedAt() {
    return revokedAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
