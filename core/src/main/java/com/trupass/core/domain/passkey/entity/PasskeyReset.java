package com.trupass.core.domain.passkey.entity;

import com.trupass.core.domain.passkey.entity.enums.PasskeyResetStatus;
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

/** 패스키를 모두 잃은 사용자의 초기화 요청(V29). 끝난 요청도 처리 기록으로 남긴다. */
@Entity
@Table(name = "passkey_resets")
public class PasskeyReset {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  private PasskeyResetStatus status;

  @Column(name = "requested_at", nullable = false)
  private Instant requestedAt;

  @Column(name = "available_at", nullable = false)
  private Instant availableAt;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

  @Column(name = "closed_at")
  private @Nullable Instant closedAt;

  @Column(name = "close_reason", length = 16)
  private @Nullable String closeReason;

  protected PasskeyReset() {}

  public PasskeyReset(Long userId, Instant requestedAt, Instant availableAt, Instant expiresAt) {
    this.userId = userId;
    this.status = PasskeyResetStatus.REQUESTED;
    this.requestedAt = requestedAt;
    this.availableAt = availableAt;
    this.expiresAt = expiresAt;
  }

  /** 기다리는 시간이 끝나 지금 초기화할 수 있는가. */
  public boolean isReady(Instant now) {
    return isOpen(now) && !now.isBefore(availableAt);
  }

  /** 아직 살아 있는 요청인가. 기한이 지났으면 상태가 REQUESTED여도 아니다. */
  public boolean isOpen(Instant now) {
    return status == PasskeyResetStatus.REQUESTED && now.isBefore(expiresAt);
  }

  public void complete(Instant now) {
    this.status = PasskeyResetStatus.COMPLETED;
    this.closedAt = now;
  }

  public void expire(Instant now) {
    this.status = PasskeyResetStatus.CANCELLED;
    this.closeReason = "EXPIRED";
    this.closedAt = now;
  }

  public Long getId() {
    return id;
  }

  public Instant getRequestedAt() {
    return requestedAt;
  }

  public Instant getAvailableAt() {
    return availableAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }
}
