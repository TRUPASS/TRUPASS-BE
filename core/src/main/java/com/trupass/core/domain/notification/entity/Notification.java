package com.trupass.core.domain.notification.entity;

import com.trupass.core.domain.notification.entity.enums.NotificationType;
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

/** 화면 위 종에 보이는 알림 한 줄(V28). */
@Entity
@Table(name = "notifications")
public class Notification {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false)
  private Long userId;

  @Enumerated(EnumType.STRING)
  @Column(name = "notification_type", nullable = false, length = 32)
  private NotificationType type;

  /** 주문 알림이 아니면 null이다. */
  @Column(name = "checkout_id")
  private @Nullable Long checkoutId;

  /** 자동 결제 알림이면 그 검색. 그 밖에는 null이다. */
  @Column(name = "search_id")
  private @Nullable Long searchId;

  @Column(nullable = false, length = 100)
  private String subject;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "read_at")
  private @Nullable Instant readAt;

  protected Notification() {}

  public Notification(
      Long userId,
      NotificationType type,
      @Nullable Long checkoutId,
      String subject,
      Instant createdAt) {
    this.userId = userId;
    this.type = type;
    this.checkoutId = checkoutId;
    this.subject = subject;
    this.createdAt = createdAt;
  }

  /** 주문 없이 끝난 자동 결제 알림. */
  public static Notification ofSearch(
      Long userId, NotificationType type, Long searchId, String subject, Instant createdAt) {
    Notification notification = new Notification(userId, type, null, subject, createdAt);
    notification.searchId = searchId;
    return notification;
  }

  public Long getId() {
    return id;
  }

  public Long getUserId() {
    return userId;
  }

  public NotificationType getType() {
    return type;
  }

  public @Nullable Long getCheckoutId() {
    return checkoutId;
  }

  public @Nullable Long getSearchId() {
    return searchId;
  }

  public String getSubject() {
    return subject;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public boolean isRead() {
    return readAt != null;
  }
}
