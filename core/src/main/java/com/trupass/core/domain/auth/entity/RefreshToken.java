package com.trupass.core.domain.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 발급한 refresh token. 원문은 저장하지 않고 SHA-256 해시만 둔다. 한 번 쓰면 폐기하고 새로 발급한다(rotation).
 *
 * <p>{@code sessionStartedAt}은 로그인한 시각이고, 교체해도 새 토큰이 그대로 이어받는다. 세션 절대 만료를 이 시각부터 잰다.
 *
 * <p>{@code sessionId}는 로그인마다 새로 만드는 무작위 세션 식별자이고, 교체해도 새 토큰이 그대로 이어받는다. access token의 {@code sid}
 * 클레임과 같은 값이다.
 */
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** user 도메인 엔티티를 직접 참조하지 않고 ID만 갖는다. */
  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Column(name = "token_hash", nullable = false, unique = true, length = 64)
  private String tokenHash;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "revoked_at")
  private Instant revokedAt;

  /** 이 컬럼이 생기기 전이나 이전 버전으로 되돌린 동안 발급된 행은 null이다. {@link #getSessionStartedAt()}으로 읽는다. */
  @Column(name = "session_started_at")
  private Instant sessionStartedAt;

  /** 이 컬럼이 생기기 전이나 이전 버전으로 되돌린 동안 발급된 행은 null이다. */
  @Column(name = "session_id", length = 64)
  private String sessionId;

  protected RefreshToken() {}

  public RefreshToken(
      Long userId,
      String tokenHash,
      Instant expiresAt,
      Instant now,
      Instant sessionStartedAt,
      String sessionId) {
    this.userId = userId;
    this.tokenHash = tokenHash;
    this.expiresAt = expiresAt;
    this.createdAt = now;
    this.sessionStartedAt = sessionStartedAt;
    this.sessionId = sessionId;
  }

  public boolean isRevoked() {
    return revokedAt != null;
  }

  public void revoke(Instant now) {
    if (revokedAt == null) {
      revokedAt = now;
    }
  }

  public Long getUserId() {
    return userId;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  /** 세션이 시작된 시각. 값이 없는 옛 행은 발급 시각을 세션 시작으로 본다. */
  public Instant getSessionStartedAt() {
    return sessionStartedAt != null ? sessionStartedAt : createdAt;
  }

  /** 세션 식별자. 값이 없는 옛 행은 null이다. */
  public @Nullable String getSessionId() {
    return sessionId;
  }
}
