package com.trupass.core.domain.document.entity;

import com.trupass.core.domain.document.entity.enums.MailReason;
import com.trupass.core.domain.document.entity.enums.MailStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** 예약 확정 · 취소 메일 한 통의 발송 대기 · 결과(V26). 새 행은 {@code DocumentMailRepository#enqueue}로만 넣는다. */
@Entity
@Table(name = "document_mails")
public class DocumentMail {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "checkout_id", nullable = false)
  private Long checkoutId;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private MailReason reason;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private MailStatus status;

  @Column(nullable = false)
  private int attempts;

  @Column(name = "next_attempt_at", nullable = false)
  private Instant nextAttemptAt;

  @Column(name = "error_code", length = 32)
  private @Nullable String errorCode;

  @Column(name = "provider_message_id", length = 200)
  private @Nullable String providerMessageId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "finished_at")
  private @Nullable Instant finishedAt;

  protected DocumentMail() {}

  /** 지금 보낼 차례인가. */
  public boolean isDue(Instant now) {
    return status == MailStatus.PENDING && !nextAttemptAt.isAfter(now);
  }

  /** 보내기 시작한다. {@code until}까지 결과가 없으면 다른 실행자가 다시 집는다. */
  public void startAttempt(Instant until) {
    this.attempts++;
    this.nextAttemptAt = until;
  }

  /** {@code attempt}번째로 시작한 실행자가 아직 맡고 있는가. */
  public boolean isOwnedBy(int attempt) {
    return status == MailStatus.PENDING && attempts == attempt;
  }

  /** 발송 서비스가 받았다. mock이면 {@code delivered}가 false다. */
  public void sent(String providerMessageId, boolean delivered, Instant now) {
    this.status = delivered ? MailStatus.SENT : MailStatus.SIMULATED;
    this.providerMessageId = providerMessageId;
    this.errorCode = null;
    this.finishedAt = now;
  }

  /** 실패했고 나중에 다시 보낸다. */
  public void retryAt(Instant at, String errorCode) {
    this.nextAttemptAt = at;
    this.errorCode = errorCode;
  }

  /** 더 시도하지 않는다. */
  public void failed(String errorCode, Instant now) {
    this.status = MailStatus.FAILED;
    this.errorCode = errorCode;
    this.finishedAt = now;
  }

  public Long getId() {
    return id;
  }

  public Long getCheckoutId() {
    return checkoutId;
  }

  public Long getUserId() {
    return userId;
  }

  public MailReason getReason() {
    return reason;
  }

  public MailStatus getStatus() {
    return status;
  }

  public int getAttempts() {
    return attempts;
  }

  public Instant getNextAttemptAt() {
    return nextAttemptAt;
  }

  public @Nullable String getErrorCode() {
    return errorCode;
  }

  public @Nullable String getProviderMessageId() {
    return providerMessageId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public @Nullable Instant getFinishedAt() {
    return finishedAt;
  }
}
