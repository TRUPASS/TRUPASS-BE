package com.trupass.core.domain.autopayment.entity;

import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentCharge;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentStatus;
import com.trupass.core.domain.autopayment.entity.enums.ResultMailStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/** 검색할 때 켠 자동 결제 한 건(V39). 끝난 것도 처리 기록으로 남긴다. */
@Entity
@Table(name = "auto_payments")
public class AutoPayment {

  /**
   * 판매자 견적으로 확정한 결제 내용.
   *
   * @param amount 결제할 금액(판매자 견적)
   * @param searchedAmount 검색에서 본 금액
   */
  public record Quote(
      Long checkoutId,
      String orderName,
      long amount,
      long searchedAmount,
      String currency,
      String cardCompany,
      String cardLast4,
      Instant expiresAt) {}

  /** 고르지 않았을 때 기다리는 시간. */
  public static final int DEFAULT_WAIT_MINUTES = 3;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "search_id", nullable = false)
  private Long searchId;

  @Column(name = "search_version_no", nullable = false)
  private int searchVersionNo;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private AutoPaymentStatus status;

  @Enumerated(EnumType.STRING)
  @Column(length = 32)
  private @Nullable AutoPaymentReason reason;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private AutoPaymentCharge charge;

  /** 검색할 때 고른 여행자. */
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(name = "traveler_ids", nullable = false)
  private List<Long> travelerIds;

  /** 판매자에게 여행자 정보를 제공하는 데 동의한 시각. */
  @Column(name = "personal_info_agreed_at", nullable = false)
  private Instant personalInfoAgreedAt;

  /** 안내 메일을 보내야 하는 기한. 검색이 끝나기 전에는 비어 있다. */
  @Column(name = "notice_deadline_at")
  private @Nullable Instant noticeDeadlineAt;

  /** 메일 링크 토큰의 SHA-256(hex). 원문은 저장하지 않는다. */
  @Column(name = "cancel_token_hash", length = 64)
  private @Nullable String cancelTokenHash;

  /** 결제할 주문. 승인하지 않은 초안은 하루 뒤 지워지고 그러면 비게 된다. */
  @Column(name = "checkout_id")
  private @Nullable Long checkoutId;

  @Column(name = "order_name", length = 100)
  private @Nullable String orderName;

  @Column private @Nullable Long amount;

  @Column(name = "searched_amount")
  private @Nullable Long searchedAmount;

  @Column(length = 3)
  private @Nullable String currency;

  @Column(name = "card_company", length = 64)
  private @Nullable String cardCompany;

  @Column(name = "card_last4", length = 4)
  private @Nullable String cardLast4;

  @Column(name = "quote_expires_at")
  private @Nullable Instant quoteExpiresAt;

  @Column(name = "notice_sent_at")
  private @Nullable Instant noticeSentAt;

  /** 결제 예정 시각(안내 메일을 보낸 시각 + 기다리는 시간). */
  @Column(name = "scheduled_at")
  private @Nullable Instant scheduledAt;

  /** 결제하지 못했다고 알리는 메일. 보낼 것이 없으면 비어 있다. */
  @Enumerated(EnumType.STRING)
  @Column(name = "result_mail_status", length = 16)
  private @Nullable ResultMailStatus resultMailStatus;

  @Column(name = "result_mail_attempts", nullable = false)
  private int resultMailAttempts;

  /** 이때부터 보낼 수 있다. 보내는 중이면 다른 실행자가 넘겨받을 수 있는 시각이다. */
  @Column(name = "result_mail_next_at")
  private @Nullable Instant resultMailNextAt;

  @Column(name = "result_mail_error", length = 32)
  private @Nullable String resultMailError;

  /** 이 자동 결제를 넘긴 조건부 자동 결제. 검색할 때 켠 것이면 null이다. */
  @Column(name = "price_watch_id")
  private @Nullable Long priceWatchId;

  /** 확정 금액이 이보다 비싸면 결제하지 않는다. 검색하면서 켤 때 결제 권한의 1회 한도이거나, 조건부 자동 결제의 목표가다. */
  @Column(name = "max_amount")
  private @Nullable Long maxAmount;

  /** 안내 메일을 보낸 뒤 결제하기까지 기다리는 시간(분). */
  @Column(name = "wait_minutes", nullable = false)
  private short waitMinutes = DEFAULT_WAIT_MINUTES;

  /** 켤 때 조건에 패스키로 서명한 기록. 조건부 자동 결제가 넘긴 것은 그쪽에 있어 비어 있다. */
  @Column(name = "signing_request_id", length = 64)
  private @Nullable String signingRequestId;

  @Column(name = "signed_payload")
  private @Nullable String signedPayload;

  @Column private @Nullable String assertion;

  @Column(name = "passkey_id")
  private @Nullable Long passkeyId;

  @Column(name = "audit_location", length = 512)
  private @Nullable String auditLocation;

  @Column(name = "audit_sha256", length = 64)
  private @Nullable String auditSha256;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "finished_at")
  private @Nullable Instant finishedAt;

  protected AutoPayment() {}

  public int getWaitMinutes() {
    return waitMinutes;
  }

  /** 안내 메일을 보낸 뒤 결제하기까지 기다리는 시간. */
  public Duration getWait() {
    return Duration.ofMinutes(waitMinutes);
  }

  /** 검색을 시작하며 켰다. 여행자 정보 제공에 동의한 시각은 지금이다. */
  public AutoPayment(
      Long userId,
      Long searchId,
      int searchVersionNo,
      List<Long> travelerIds,
      long maxAmount,
      int waitMinutes,
      TermsSignature signature,
      Instant now) {
    this.userId = userId;
    this.searchId = searchId;
    this.searchVersionNo = searchVersionNo;
    this.status = AutoPaymentStatus.PREPARING;
    this.charge = AutoPaymentCharge.NONE;
    this.travelerIds = List.copyOf(travelerIds);
    this.personalInfoAgreedAt = now;
    this.maxAmount = maxAmount;
    this.waitMinutes = (short) waitMinutes;
    this.signingRequestId = signature.signingRequestId();
    this.signedPayload = signature.signedPayload();
    this.assertion = signature.assertion();
    this.passkeyId = signature.passkeyId();
    this.auditLocation = signature.auditLocation();
    this.auditSha256 = signature.auditSha256();
    this.createdAt = now;
    this.updatedAt = now;
  }

  /** 검색이 끝났다. 이 기한까지 안내 메일을 보내지 못하면 결제하지 않는다. */
  public void searchCompleted(Instant noticeDeadlineAt, Instant now) {
    requireStatus(AutoPaymentStatus.PREPARING);
    this.noticeDeadlineAt = noticeDeadlineAt;
    this.updatedAt = now;
  }

  /** 견적을 받았다. */
  public void quoted(Quote quote, Instant now) {
    requireStatus(AutoPaymentStatus.PREPARING);
    this.checkoutId = quote.checkoutId();
    this.orderName = quote.orderName();
    this.amount = quote.amount();
    this.searchedAmount = quote.searchedAmount();
    this.currency = quote.currency();
    this.cardCompany = quote.cardCompany();
    this.cardLast4 = quote.cardLast4();
    this.quoteExpiresAt = quote.expiresAt();
    this.updatedAt = now;
  }

  /** 안내 메일에 넣을 멈추기 링크를 만들었다. */
  public void cancelTokenIssued(String hash, Instant now) {
    requireStatus(AutoPaymentStatus.PREPARING);
    this.cancelTokenHash = hash;
    this.updatedAt = now;
  }

  /** 안내 메일을 보냈다. 이때부터 결제 예정 시각까지 센다. */
  public void noticeSent(Instant sentAt, Instant scheduledAt) {
    requireStatus(AutoPaymentStatus.PREPARING);
    this.status = AutoPaymentStatus.SCHEDULED;
    this.noticeSentAt = sentAt;
    this.scheduledAt = scheduledAt;
    this.updatedAt = sentAt;
  }

  /** 결제를 시작한다. 주문을 승인하는 트랜잭션에 함께 적는다. */
  public void paying(Instant now) {
    requireStatus(AutoPaymentStatus.SCHEDULED);
    this.status = AutoPaymentStatus.PAYING;
    this.charge = AutoPaymentCharge.PENDING;
    this.updatedAt = now;
  }

  /** 예약이 확정됐다. */
  public void completed(Instant now) {
    requireStatus(AutoPaymentStatus.PAYING);
    this.status = AutoPaymentStatus.COMPLETED;
    this.charge = AutoPaymentCharge.PAID;
    this.updatedAt = now;
    this.finishedAt = now;
  }

  /** 결제 직전 확인에서 막혔다. 돈은 움직이지 않았다. */
  public void notPaid(AutoPaymentReason reason, Instant now) {
    requireStatus(AutoPaymentStatus.SCHEDULED);
    close(AutoPaymentStatus.FAILED, reason, now);
    queueResultMail(now);
  }

  /** 결제를 시작했지만 예약하지 못했다. */
  public void failed(AutoPaymentReason reason, AutoPaymentCharge charge, Instant now) {
    requireStatus(AutoPaymentStatus.PAYING);
    this.status = AutoPaymentStatus.FAILED;
    this.reason = reason;
    this.charge = charge;
    this.updatedAt = now;
    this.finishedAt = now;
    queueResultMail(now);
  }

  /** 조건이 맞지 않아 결제하지 않는다. */
  public void skip(AutoPaymentReason reason, Instant now) {
    close(AutoPaymentStatus.SKIPPED, reason, now);
    queueResultMail(now);
  }

  /** 이번 회차에는 결제하지 않고 다음 회차를 기다린다. 끝난 것이 아니라 메일로 알리지 않는다. */
  public void skipRound(AutoPaymentReason reason, Instant now) {
    close(AutoPaymentStatus.SKIPPED, reason, now);
  }

  private void queueResultMail(Instant now) {
    this.resultMailStatus = ResultMailStatus.PENDING;
    this.resultMailNextAt = now;
  }

  public boolean resultMailDue(Instant now) {
    return resultMailStatus == ResultMailStatus.PENDING
        && resultMailNextAt != null
        && !now.isBefore(resultMailNextAt);
  }

  /** 보내기 시작한다. {@code leaseUntil}까지 결과를 적지 못하면 다른 실행자가 다시 보낸다. */
  public void resultMailAttempted(Instant leaseUntil) {
    this.resultMailAttempts++;
    this.resultMailNextAt = leaseUntil;
  }

  public boolean resultMailOwnedBy(int attempt) {
    return resultMailStatus == ResultMailStatus.PENDING && resultMailAttempts == attempt;
  }

  public void resultMailSent() {
    this.resultMailStatus = ResultMailStatus.SENT;
    this.resultMailNextAt = null;
    this.resultMailError = null;
  }

  public void resultMailRetryAt(Instant nextAt, String errorCode) {
    this.resultMailNextAt = nextAt;
    this.resultMailError = errorCode;
  }

  public void resultMailFailed(String errorCode) {
    this.resultMailStatus = ResultMailStatus.FAILED;
    this.resultMailNextAt = null;
    this.resultMailError = errorCode;
  }

  /** 사용자가 한 일로 멈춘다. */
  public void cancel(AutoPaymentReason reason, Instant now) {
    close(AutoPaymentStatus.CANCELLED, reason, now);
  }

  private void close(AutoPaymentStatus closed, AutoPaymentReason reason, Instant now) {
    if (!status.waiting()) {
      throw new IllegalStateException("auto payment " + id + " is " + status);
    }
    this.status = closed;
    this.reason = reason;
    this.updatedAt = now;
    this.finishedAt = now;
  }

  private void requireStatus(AutoPaymentStatus expected) {
    if (status != expected) {
      throw new IllegalStateException("auto payment " + id + " is " + status);
    }
  }

  public Long getId() {
    return id;
  }

  public Long getUserId() {
    return userId;
  }

  public Long getSearchId() {
    return searchId;
  }

  public int getSearchVersionNo() {
    return searchVersionNo;
  }

  public AutoPaymentStatus getStatus() {
    return status;
  }

  public @Nullable AutoPaymentReason getReason() {
    return reason;
  }

  public AutoPaymentCharge getCharge() {
    return charge;
  }

  public List<Long> getTravelerIds() {
    return travelerIds;
  }

  public Instant getPersonalInfoAgreedAt() {
    return personalInfoAgreedAt;
  }

  public @Nullable Instant getNoticeDeadlineAt() {
    return noticeDeadlineAt;
  }

  public @Nullable Long getCheckoutId() {
    return checkoutId;
  }

  public @Nullable String getOrderName() {
    return orderName;
  }

  public @Nullable Long getAmount() {
    return amount;
  }

  public @Nullable Long getSearchedAmount() {
    return searchedAmount;
  }

  public @Nullable String getCurrency() {
    return currency;
  }

  public @Nullable String getCardCompany() {
    return cardCompany;
  }

  public @Nullable String getCardLast4() {
    return cardLast4;
  }

  public @Nullable Instant getQuoteExpiresAt() {
    return quoteExpiresAt;
  }

  public @Nullable Instant getNoticeSentAt() {
    return noticeSentAt;
  }

  public @Nullable Instant getScheduledAt() {
    return scheduledAt;
  }

  public int getResultMailAttempts() {
    return resultMailAttempts;
  }

  public @Nullable String getResultMailError() {
    return resultMailError;
  }

  public @Nullable Long getPriceWatchId() {
    return priceWatchId;
  }

  public @Nullable Long getMaxAmount() {
    return maxAmount;
  }

  public @Nullable String getSigningRequestId() {
    return signingRequestId;
  }

  public @Nullable String getSignedPayload() {
    return signedPayload;
  }

  public @Nullable String getAssertion() {
    return assertion;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public @Nullable Instant getFinishedAt() {
    return finishedAt;
  }
}
