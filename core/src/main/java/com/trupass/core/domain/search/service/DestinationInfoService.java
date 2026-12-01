package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.TravelInfoClient;
import com.trupass.core.domain.search.dto.SearchResDTO;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * 목적지 여행 정보(외교부 여행경보 · 무비자). 두 표를 메모리에 두고 따로 새로 받는다.
 *
 * <ul>
 *   <li>여행경보는 6시간, 무비자는 24시간 쓴다. 실패하거나 비어 오면 가지고 있던 표를 쓰고 10분 뒤부터 간격을 두 배로 늘려(표의 유효 시간까지) 다시 받는다.
 *   <li>사흘보다 오래된 표는 보여 주지 않는다.
 *   <li>{@link #lookup}은 호출한 스레드에서 외부를 부르지 않고 예외도 던지지 않는다. 읽기 전용 트랜잭션 안에서 불러도 된다.
 *   <li>키가 없으면 부르지 않고 늘 null이다.
 * </ul>
 */
@Service
public class DestinationInfoService implements DisposableBean {
  static final Duration ADVISORY_TTL = Duration.ofHours(6);
  static final Duration VISA_TTL = Duration.ofHours(24);
  static final Duration RETRY = Duration.ofMinutes(10);
  static final Duration MAX_AGE = Duration.ofDays(3);

  private static final Logger log = LoggerFactory.getLogger(DestinationInfoService.class);

  private final TravelInfoClient client;
  private final Clock clock;
  private final Executor executor;
  private final Table<DestinationBadgeRules.Advisory> advisories;
  private final Table<DestinationBadgeRules.Visa> visas;

  @Autowired
  public DestinationInfoService(TravelInfoClient client, Clock clock) {
    this(client, clock, virtualThreadExecutor());
  }

  DestinationInfoService(TravelInfoClient client, Clock clock, Executor executor) {
    this.client = client;
    this.clock = clock;
    this.executor = executor;
    this.advisories =
        new Table<>(
            "advisory",
            ADVISORY_TTL,
            () -> DestinationBadgeRules.advisoryTable(client.advisories()));
    this.visas =
        new Table<>("visa", VISA_TTL, () -> DestinationBadgeRules.visaTable(client.entryVisas()));
  }

  private static SimpleAsyncTaskExecutor virtualThreadExecutor() {
    SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("destination-info-");
    executor.setVirtualThreads(true);
    return executor;
  }

  /** 시작할 때 두 표를 미리 받아 온다. 키가 없으면 아무것도 하지 않는다. */
  @EventListener(ApplicationReadyEvent.class)
  void warmUp() {
    if (!client.configured()) {
      return;
    }
    Instant now = clock.instant();
    advisories.triggerIfDue(now);
    visas.triggerIfDue(now);
  }

  /**
   * 목적지 나라의 여행 정보. 키가 없거나, 국내이거나, 조회 표에 없는 나라이거나, 아직 받은 표가 없으면 null이다. 새로 받을 때가 된 표는 따로 받게 하고 가지고
   * 있던 값을 바로 준다.
   */
  public SearchResDTO.DestinationInfo lookup(String countryCode, String countryName) {
    try {
      if (!client.configured()
          || countryCode == null
          || "KR".equals(countryCode)
          || !DestinationBadgeRules.inCatalog(countryCode)
          || countryName == null
          || countryName.isBlank()) {
        return null;
      }
      Instant now = clock.instant();
      advisories.triggerIfDue(now);
      visas.triggerIfDue(now);
      Snapshot<DestinationBadgeRules.Advisory> advisorySnapshot = advisories.usable(now);
      Snapshot<DestinationBadgeRules.Visa> visaSnapshot = visas.usable(now);
      DestinationBadgeRules.Advisory advisory =
          advisorySnapshot == null ? null : advisorySnapshot.values().get(countryCode);
      DestinationBadgeRules.Visa visa =
          visaSnapshot == null ? null : visaSnapshot.values().get(countryCode);
      if (advisory == null && visa == null) {
        return null;
      }
      Instant checkedAt;
      if (advisory != null && visa != null) {
        checkedAt =
            advisorySnapshot.fetchedAt().isBefore(visaSnapshot.fetchedAt())
                ? advisorySnapshot.fetchedAt()
                : visaSnapshot.fetchedAt();
      } else {
        checkedAt = advisory != null ? advisorySnapshot.fetchedAt() : visaSnapshot.fetchedAt();
      }
      return new SearchResDTO.DestinationInfo(
          countryCode,
          countryName,
          advisory == null ? null : advisory.level(),
          advisory == null ? null : advisory.label(),
          advisory == null ? null : advisory.tone(),
          visa == null ? null : visa.freeDays(),
          visa == null ? null : visa.label(),
          checkedAt);
    } catch (RuntimeException e) {
      log.warn("destination info lookup failed: {}", e.getClass().getSimpleName());
      return null;
    }
  }

  @Override
  public void destroy() throws Exception {
    if (executor instanceof AutoCloseable closeable) {
      closeable.close();
    }
  }

  /** 받은 표 하나. 나라 코드별 값과 받은 시각이다. */
  private record Snapshot<T>(Map<String, T> values, Instant fetchedAt) {}

  /** 따로 새로 받는 표 하나. 한 번에 하나만 받는다. */
  private final class Table<T> {
    private final String name;
    private final Duration ttl;
    private final Supplier<Map<String, T>> loader;
    private final AtomicReference<Snapshot<T>> snapshot = new AtomicReference<>();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Instant nextAttemptAt = Instant.MIN;
    private volatile int failures;

    Table(String name, Duration ttl, Supplier<Map<String, T>> loader) {
      this.name = name;
      this.ttl = ttl;
      this.loader = loader;
    }

    void triggerIfDue(Instant now) {
      if (now.isBefore(nextAttemptAt)) {
        return;
      }
      if (!refreshing.compareAndSet(false, true)) {
        return;
      }
      try {
        executor.execute(this::refresh);
      } catch (RejectedExecutionException e) {
        refreshing.set(false);
        log.info("destination info refresh not started: table={}", name);
      }
    }

    /** 사흘이 넘지 않은 표. 없으면 null이다. */
    Snapshot<T> usable(Instant now) {
      Snapshot<T> current = snapshot.get();
      if (current == null || current.fetchedAt().plus(MAX_AGE).isBefore(now)) {
        return null;
      }
      return current;
    }

    private void refresh() {
      try {
        String reason;
        try {
          Map<String, T> values = loader.get();
          if (values != null && !values.isEmpty()) {
            Instant now = clock.instant();
            snapshot.set(new Snapshot<>(Map.copyOf(values), now));
            failures = 0;
            nextAttemptAt = now.plus(ttl);
            return;
          }
          reason = "empty";
        } catch (TravelInfoClient.Unavailable e) {
          reason = e.getMessage();
        } catch (RuntimeException e) {
          reason = e.getClass().getSimpleName();
        }
        failures++;
        Duration backoff = RETRY.multipliedBy(1L << Math.min(failures - 1, 20));
        nextAttemptAt = clock.instant().plus(backoff.compareTo(ttl) > 0 ? ttl : backoff);
        log.warn("destination info refresh failed: table={} reason={}", name, reason);
      } finally {
        refreshing.set(false);
      }
    }
  }
}
