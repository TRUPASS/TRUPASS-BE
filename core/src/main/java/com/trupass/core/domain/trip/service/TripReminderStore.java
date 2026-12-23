package com.trupass.core.domain.trip.service;

import com.trupass.core.domain.trip.event.DepartureReminderEvent;
import com.trupass.core.domain.trip.event.DepartureReminderEvent.Timing;
import com.trupass.core.domain.trip.repository.TripReminderRepository;
import com.trupass.core.domain.user.service.UserService;
import java.time.Clock;
import java.util.Collection;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 출발 전 안내 기록. 안내했다는 기록과 알림 · 메일을 한 트랜잭션에 적어, 모두 남거나 모두 남지 않는다. */
@Component
class TripReminderStore {
  private final TripReminderRepository repository;
  private final UserService userService;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  TripReminderStore(
      TripReminderRepository repository,
      UserService userService,
      ApplicationEventPublisher events,
      Clock clock) {
    this.repository = repository;
    this.userService = userService;
    this.events = events;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public Set<Long> reminded(Collection<Long> checkoutIds, Timing timing) {
    return checkoutIds.isEmpty() ? Set.of() : repository.findReminded(checkoutIds, timing);
  }

  /**
   * 한 번만 안내한다. 탈퇴한 회원이면 적기만 하고 알리지 않는다.
   *
   * @return 이번에 알렸으면 true
   */
  @Transactional
  public boolean remind(DepartureReminderEvent reminder) {
    if (repository.markReminded(reminder.checkoutId(), reminder.timing().name(), clock.instant())
        == 0) {
      return false;
    }
    if (userService.findMailAddress(reminder.userId()).isEmpty()) {
      return false;
    }
    events.publishEvent(reminder);
    return true;
  }
}
