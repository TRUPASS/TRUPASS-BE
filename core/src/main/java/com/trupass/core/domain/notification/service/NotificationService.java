package com.trupass.core.domain.notification.service;

import com.trupass.core.domain.autopayment.event.AutoPaymentNotPaidEvent;
import com.trupass.core.domain.autopayment.event.PriceWatchEndedEvent;
import com.trupass.core.domain.checkout.event.CheckoutNoticeEvent;
import com.trupass.core.domain.notification.dto.NotificationResDTO;
import com.trupass.core.domain.notification.entity.Notification;
import com.trupass.core.domain.notification.entity.enums.NotificationType;
import com.trupass.core.domain.notification.repository.NotificationRepository;
import com.trupass.core.domain.passkey.event.PasskeyResetNoticeEvent;
import com.trupass.core.domain.trip.event.DepartureReminderEvent;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import java.time.Clock;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 화면 위 종에 보이는 알림. 주문 결과가 정해질 때 적고, 사용자가 읽는다. 메일은 문서 도메인이 따로 보낸다. */
@Service
public class NotificationService {
  private final NotificationRepository repository;
  private final Clock clock;

  public NotificationService(NotificationRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  /** 주문 결과를 적는 트랜잭션에 알림을 함께 적는다. 결과가 되돌려지면 알림도 남지 않는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onCheckoutNotice(CheckoutNoticeEvent event) {
    repository.save(
        new Notification(
            event.userId(),
            type(event.notice()),
            event.checkoutId(),
            event.orderName(),
            clock.instant()));
  }

  /** 자동 결제를 끝내는 트랜잭션에 알림을 함께 적는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onAutoPaymentNotPaid(AutoPaymentNotPaidEvent event) {
    repository.save(
        Notification.ofSearch(
            event.userId(),
            NotificationType.AUTO_PAYMENT_NOT_PAID,
            event.searchId(),
            event.subject(),
            clock.instant()));
  }

  /** 조건부 자동 결제를 끝내는 트랜잭션에 알림을 함께 적는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onPriceWatchEnded(PriceWatchEndedEvent event) {
    repository.save(
        Notification.ofSearch(
            event.userId(),
            NotificationType.PRICE_WATCH_ENDED,
            event.searchId(),
            event.subject(),
            clock.instant()));
  }

  /** 패스키 초기화 요청 · 완료를 적는 트랜잭션에 알림을 함께 적는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onPasskeyReset(PasskeyResetNoticeEvent event) {
    repository.save(
        new Notification(
            event.userId(),
            switch (event.stage()) {
              case REQUESTED -> NotificationType.PASSKEY_RESET_REQUESTED;
              case COMPLETED -> NotificationType.PASSKEY_RESET_COMPLETED;
            },
            null,
            "패스키 초기화",
            clock.instant()));
  }

  /** 출발 전 안내를 적는 트랜잭션에 알림을 함께 적는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onDepartureReminder(DepartureReminderEvent event) {
    repository.save(
        new Notification(
            event.userId(),
            switch (event.timing()) {
              case WITHIN_WEEK -> NotificationType.DEPARTURE_SOON;
              case TOMORROW -> NotificationType.DEPARTURE_TOMORROW;
            },
            event.checkoutId(),
            event.title(),
            clock.instant()));
  }

  /** 탈퇴하면 그 회원의 알림을 모두 지운다. 탈퇴 트랜잭션 안에서 돈다. */
  @EventListener
  @Transactional
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    repository.deleteAllByUserId(event.userId());
  }

  /**
   * 내 알림을 최근 순으로 준다.
   *
   * @param before 이 알림보다 앞선 것만. 첫 쪽이면 null
   */
  @Transactional(readOnly = true)
  public NotificationResDTO.NotificationPage list(Long userId, @Nullable Long before, int size) {
    // 하나 더 읽어 다음 쪽이 있는지 본다.
    List<Notification> found =
        repository.findByUserIdAndIdLessThanOrderByIdDesc(
            userId, before == null ? Long.MAX_VALUE : before, Limit.of(size + 1));
    List<Notification> page = found.subList(0, Math.min(size, found.size()));
    return new NotificationResDTO.NotificationPage(
        page.stream()
            .map(n ->
                new NotificationResDTO.NotificationItem(
                    n.getId(),
                    n.getType(),
                    n.getSubject(),
                    n.getCheckoutId(),
                    n.getSearchId(),
                    n.getCreatedAt(),
                    n.isRead()))
            .toList(),
        repository.countByUserIdAndReadAtIsNull(userId),
        found.size() > size ? page.getLast().getId() : null);
  }

  @Transactional(readOnly = true)
  public NotificationResDTO.UnreadCount unreadCount(Long userId) {
    return new NotificationResDTO.UnreadCount(repository.countByUserIdAndReadAtIsNull(userId));
  }

  /** {@code upTo}까지의 내 알림을 읽은 것으로 한다. 여러 번 불러도 처음 읽은 시각이 남는다. */
  @Transactional
  public NotificationResDTO.UnreadCount read(Long userId, long upTo) {
    repository.markRead(userId, upTo, clock.instant());
    return new NotificationResDTO.UnreadCount(repository.countByUserIdAndReadAtIsNull(userId));
  }

  private static NotificationType type(CheckoutNoticeEvent.Notice notice) {
    return switch (notice) {
      case CONFIRMED -> NotificationType.BOOKING_CONFIRMED;
      case FAILED -> NotificationType.BOOKING_FAILED;
      case UNDER_REVIEW -> NotificationType.BOOKING_UNDER_REVIEW;
      case CANCELLED -> NotificationType.BOOKING_CANCELLED;
      case CANCELLATION_REJECTED -> NotificationType.CANCELLATION_REJECTED;
    };
  }
}
