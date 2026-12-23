package com.trupass.core.domain.trip.service;

import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedTrip;
import com.trupass.core.domain.trip.event.DepartureReminderEvent;
import com.trupass.core.domain.trip.event.DepartureReminderEvent.Timing;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 곧 떠나는 여행을 알린다. 출발 일주일 전과 하루 전에 한 번씩, 화면 알림과 메일로 보낸다({@link DepartureReminderEvent}).
 *
 * <ul>
 *   <li>확정된 여행만 알린다. 취소했거나 취소하는 중이거나 확인 중인 여행은 알리지 않는다.
 *   <li>안내할 날이 된 뒤에 예약한 여행은 그 안내를 건너뛴다(방금 확정 메일을 받았다).
 *   <li>한국 시간 9시부터 21시까지만 보낸다.
 * </ul>
 */
@Component
class DepartureReminder {
  private static final Logger log = LoggerFactory.getLogger(DepartureReminder.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final LocalTime OPEN = LocalTime.of(9, 0);
  private static final LocalTime CLOSE = LocalTime.of(21, 0);

  private final CheckoutTripService checkoutTripService;
  private final TripReminderStore store;
  private final Clock clock;

  DepartureReminder(CheckoutTripService checkoutTripService, TripReminderStore store, Clock clock) {
    this.checkoutTripService = checkoutTripService;
    this.store = store;
    this.clock = clock;
  }

  /** 여러 서버가 함께 돌아도 안내 기록의 unique로 한 번만 보낸다. */
  @Scheduled(
      initialDelayString = "${trupass.trip.reminder-interval:10m}",
      fixedRateString = "${trupass.trip.reminder-interval:10m}")
  void remindDue() {
    ZonedDateTime now = clock.instant().atZone(SEOUL);
    if (now.toLocalTime().isBefore(OPEN) || !now.toLocalTime().isBefore(CLOSE)) {
      return;
    }
    for (Timing timing : Timing.values()) {
      remindDue(timing, now.toLocalDate());
    }
  }

  private void remindDue(Timing timing, LocalDate today) {
    List<BookedTrip> trips =
        checkoutTripService
            .departing(today.plusDays(timing.lastDay()), today.plusDays(timing.firstDay()))
            .stream()
            .filter(b -> bookedBeforeDue(b, timing))
            .toList();
    Set<Long> reminded =
        store.reminded(trips.stream().map(b -> b.checkout().getId()).toList(), timing);
    int sent = 0;
    for (BookedTrip booked : trips) {
      Long checkoutId = booked.checkout().getId();
      if (reminded.contains(checkoutId)) {
        continue;
      }
      try {
        if (store.remind(
            new DepartureReminderEvent(
                checkoutId, booked.checkout().getUserId(), booked.trip().title(), timing))) {
          sent++;
        }
      } catch (RuntimeException e) {
        // 한 여행이 잘못돼도 나머지는 알린다.
        log.error("departure reminder failed: checkout={} timing={}", checkoutId, timing, e);
      }
    }
    if (sent > 0) {
      log.info("departure reminders queued: timing={} count={}", timing, sent);
    }
  }

  /** 안내할 날이 되기 전에 예약했는가. */
  private static boolean bookedBeforeDue(BookedTrip booked, Timing timing) {
    Instant approvedAt = booked.checkout().getApprovedAt();
    LocalDate dueOn = booked.trip().getStartDate().minusDays(timing.firstDay());
    return approvedAt == null || LocalDate.ofInstant(approvedAt, SEOUL).isBefore(dueOn);
  }
}
