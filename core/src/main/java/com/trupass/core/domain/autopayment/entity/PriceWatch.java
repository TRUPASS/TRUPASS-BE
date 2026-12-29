package com.trupass.core.domain.autopayment.entity;

import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
import com.trupass.core.global.common.Money;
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
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * 조건부 자동 결제 예약. 목표가에 닿을 때까지 회차마다 다시 검색한다.
 *
 * <p>{@code WATCHING → SEARCHING → WATCHING}을 되풀이하다가, 목표가 이하면 {@code BUYING}으로 바꾸고 자동 결제({@link
 * AutoPayment})에 넘긴다. 확정 견적이 목표가를 넘으면 {@code WATCHING}으로 돌아온다. 결제를 시작한 뒤에는 돌아오지 않는다.
 */
@Entity
@Table(name = "price_watches")
public class PriceWatch {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "source_search_id", nullable = false)
  private Long sourceSearchId;

  @Column(name = "source_version_no", nullable = false)
  private int sourceVersionNo;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private PriceWatchStatus status;

  @Enumerated(EnumType.STRING)
  @Column(length = 32)
  private @Nullable AutoPaymentReason reason;

  @Column(name = "target_amount", nullable = false)
  private long targetAmount;

  @Column(nullable = false, length = 3)
  private String currency;

  @Column(name = "deadline_at", nullable = false)
  private Instant deadlineAt;

  @Column(nullable = false, length = 100)
  private String destination;

  @Column(name = "departure_date", nullable = false)
  private LocalDate departureDate;

  @Column(name = "return_date", nullable = false)
  private LocalDate returnDate;

  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(name = "traveler_ids", nullable = false)
  private List<Long> travelerIds;

  @Column(name = "personal_info_agreed_at", nullable = false)
  private Instant personalInfoAgreedAt;

  @Column(name = "interval_hours", nullable = false)
  private short intervalHours;

  @Column(name = "check_hour", nullable = false)
  private short checkHour;

  @Column(name = "check_minute", nullable = false)
  private short checkMinute;

  @Column(name = "wait_minutes", nullable = false)
  private short waitMinutes;

  @Column(name = "night_payment_agreed", nullable = false)
  private boolean nightPaymentAgreed;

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

  @Column(name = "next_check_at")
  private @Nullable Instant nextCheckAt;

  @Column(name = "round_count", nullable = false)
  private int roundCount;

  @Column(name = "round_search_id")
  private @Nullable Long roundSearchId;

  @Column(name = "last_amount")
  private @Nullable Long lastAmount;

  @Column(name = "lowest_amount")
  private @Nullable Long lowestAmount;

  @Column(name = "last_checked_at")
  private @Nullable Instant lastCheckedAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "finished_at")
  private @Nullable Instant finishedAt;

  protected PriceWatch() {}

  /**
   * 조건에 패스키로 서명한 기록.
   *
   * @param signedPayload 서명한 원문
   * @param assertion 검증한 서명 값(credential JSON)
   * @param auditLocation 원본을 보관한 위치
   */
  public record Signature(
      String signingRequestId,
      String signedPayload,
      String assertion,
      Long passkeyId,
      String auditLocation,
      String auditSha256) {}

  /** 여행자 정보 제공에 동의한 시각은 지금이다. 첫 회차는 일정에서 지금 다음으로 오는 때다. */
  public PriceWatch(Long userId, PriceWatchTerms terms, Signature signature, Instant now) {
    this.userId = userId;
    this.sourceSearchId = terms.searchId();
    this.sourceVersionNo = terms.versionNo();
    this.destination = terms.destination();
    this.departureDate = terms.departureDate();
    this.returnDate = terms.returnDate();
    this.targetAmount = terms.targetAmount();
    this.currency = terms.currency();
    this.deadlineAt = terms.deadlineAt();
    this.travelerIds = terms.travelerIds();
    this.personalInfoAgreedAt = now;
    this.status = PriceWatchStatus.WATCHING;
    this.intervalHours = (short) terms.schedule().intervalHours();
    this.checkHour = (short) terms.schedule().hour();
    this.checkMinute = (short) terms.schedule().minute();
    this.waitMinutes = (short) terms.waitMinutes();
    this.nightPaymentAgreed = terms.nightPaymentAgreed();
    this.signingRequestId = signature.signingRequestId();
    this.signedPayload = signature.signedPayload();
    this.assertion = signature.assertion();
    this.passkeyId = signature.passkeyId();
    this.auditLocation = signature.auditLocation();
    this.auditSha256 = signature.auditSha256();
    this.nextCheckAt = terms.schedule().nextAfter(now);
    this.createdAt = now;
    this.updatedAt = now;
  }

  /** 지금 저장된 조건. 서명한 원문과 대조할 때 쓴다. */
  public PriceWatchTerms getTerms() {
    return new PriceWatchTerms(
        sourceSearchId,
        sourceVersionNo,
        destination,
        departureDate,
        returnDate,
        targetAmount,
        currency,
        getDeadline(),
        travelerIds,
        getSchedule(),
        waitMinutes,
        nightPaymentAgreed);
  }

  /** 기한으로 고른 날. 저장한 시각은 그 다음 날 0시다. */
  public LocalDate getDeadline() {
    return LocalDate.ofInstant(deadlineAt, PriceWatchSchedule.SEOUL).minusDays(1);
  }

  /** 회차를 시작하거나, 끝나지 않는 회차를 포기할 차례인가. */
  public boolean due(Instant now) {
    return (status == PriceWatchStatus.WATCHING || status == PriceWatchStatus.SEARCHING)
        && nextCheckAt != null
        && !now.isBefore(nextCheckAt);
  }

  public boolean expired(Instant now) {
    return !now.isBefore(deadlineAt);
  }

  /** 이때 결제하면 동의하지 않은 밤에 결제하게 되는가. */
  public boolean nightBlocked(Instant payAt) {
    return !nightPaymentAgreed && PriceWatchSchedule.isNight(payAt);
  }

  /** 이번 회차의 검색을 시작했다. {@code giveUpAt}(기한이 먼저면 기한)까지 끝나지 않으면 회차를 포기한다. */
  public void searching(Long searchId, Instant giveUpAt, Instant now) {
    requireStatus(PriceWatchStatus.WATCHING);
    this.status = PriceWatchStatus.SEARCHING;
    this.roundSearchId = searchId;
    this.roundCount++;
    this.nextCheckAt = untilDeadline(giveUpAt);
    this.updatedAt = now;
  }

  /** 지금은 검색할 수 없어 회차를 시작하지 않고 조금 뒤에 다시 본다. */
  public void postpone(Instant until, Instant now) {
    requireStatus(PriceWatchStatus.WATCHING);
    this.nextCheckAt = untilDeadline(until);
    this.updatedAt = now;
  }

  /** 이번 회차에 본 가격. 조건을 지킨 조합이 없었으면 null이다. */
  public void checked(@Nullable Long amount, Instant now) {
    requireStatus(PriceWatchStatus.SEARCHING);
    this.lastAmount = amount;
    this.lastCheckedAt = now;
    if (amount != null && (lowestAmount == null || amount < lowestAmount)) {
      this.lowestAmount = amount;
    }
    this.updatedAt = now;
  }

  /** 자동 결제로 넘겼다. */
  public void buying(Instant now) {
    requireStatus(PriceWatchStatus.SEARCHING);
    this.status = PriceWatchStatus.BUYING;
    this.nextCheckAt = null;
    this.updatedAt = now;
  }

  /** 이번 회차에는 결제하지 않고 다음 회차를 기다린다. */
  public void waitForNextRound(Instant now) {
    waitUntil(getSchedule().nextAfter(now), now);
  }

  /** 이번 회차를 끝내고 정한 시각에 다시 본다. */
  public void waitUntil(Instant nextCheckAt, Instant now) {
    if (status != PriceWatchStatus.SEARCHING && status != PriceWatchStatus.BUYING) {
      throw illegal();
    }
    this.status = PriceWatchStatus.WATCHING;
    this.nextCheckAt = untilDeadline(nextCheckAt);
    this.updatedAt = now;
  }

  public void completed(Instant now) {
    requireStatus(PriceWatchStatus.BUYING);
    finish(PriceWatchStatus.COMPLETED, null, now);
  }

  public void expire(Instant now) {
    if (status != PriceWatchStatus.WATCHING && status != PriceWatchStatus.SEARCHING) {
      throw illegal();
    }
    finish(PriceWatchStatus.EXPIRED, null, now);
  }

  public void cancel(AutoPaymentReason reason, Instant now) {
    finish(PriceWatchStatus.CANCELLED, reason, now);
  }

  public void fail(AutoPaymentReason reason, Instant now) {
    finish(PriceWatchStatus.FAILED, reason, now);
  }

  private void finish(PriceWatchStatus finished, @Nullable AutoPaymentReason why, Instant now) {
    if (!status.active()) {
      throw illegal();
    }
    this.status = finished;
    this.reason = why;
    this.nextCheckAt = null;
    this.updatedAt = now;
    this.finishedAt = now;
  }

  /** 기한이 되면 바로 끝내도록 그보다 늦추지 않는다. */
  private Instant untilDeadline(Instant at) {
    return at.isBefore(deadlineAt) ? at : deadlineAt;
  }

  private void requireStatus(PriceWatchStatus expected) {
    if (status != expected) {
      throw illegal();
    }
  }

  private IllegalStateException illegal() {
    return new IllegalStateException("price watch " + id + " is " + status);
  }

  public Long getId() {
    return id;
  }

  public Long getUserId() {
    return userId;
  }

  public Long getSourceSearchId() {
    return sourceSearchId;
  }

  public int getSourceVersionNo() {
    return sourceVersionNo;
  }

  public PriceWatchStatus getStatus() {
    return status;
  }

  public @Nullable AutoPaymentReason getReason() {
    return reason;
  }

  public Money getTarget() {
    return new Money(targetAmount, currency);
  }

  public Instant getDeadlineAt() {
    return deadlineAt;
  }

  public String getDestination() {
    return destination;
  }

  public LocalDate getDepartureDate() {
    return departureDate;
  }

  public LocalDate getReturnDate() {
    return returnDate;
  }

  public List<Long> getTravelerIds() {
    return travelerIds;
  }

  public Instant getPersonalInfoAgreedAt() {
    return personalInfoAgreedAt;
  }

  public PriceWatchSchedule getSchedule() {
    return new PriceWatchSchedule(intervalHours, checkHour, checkMinute);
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

  public int getWaitMinutes() {
    return waitMinutes;
  }

  public boolean isNightPaymentAgreed() {
    return nightPaymentAgreed;
  }

  public @Nullable Instant getNextCheckAt() {
    return nextCheckAt;
  }

  public int getRoundCount() {
    return roundCount;
  }

  public @Nullable Long getRoundSearchId() {
    return roundSearchId;
  }

  public @Nullable Long getLastAmount() {
    return lastAmount;
  }

  public @Nullable Long getLowestAmount() {
    return lowestAmount;
  }

  public @Nullable Instant getLastCheckedAt() {
    return lastCheckedAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public @Nullable Instant getFinishedAt() {
    return finishedAt;
  }
}
