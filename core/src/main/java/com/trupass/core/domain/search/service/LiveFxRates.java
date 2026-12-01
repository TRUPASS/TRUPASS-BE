package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.FxRateClient;
import com.trupass.core.domain.search.client.FxRateClients;
import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import com.trupass.core.global.config.TrupassProperties;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 실시간 환율. 공급원(Frankfurter → ExchangeRate-API)에서 받은 USD 기준 표로 통화별 원화 값을 만들고, 못 받은 통화는 고정 환율({@code
 * trupass.search.krw-rates})을 쓴다.
 *
 * <ul>
 *   <li>검색 스레드는 기다리지 않는다. 새로 받을 때가 되면 따로 받아 오고, 그동안은 가지고 있던 값을 쓴다.
 *   <li>받은 표는 {@value #TTL_HOURS}시간 쓰고, 실패한 공급원은 30분 뒤에 다시 부른다.
 *   <li>기준 시각이 4일보다 오래됐거나, 하루 넘게 앞서거나, 공급원이 밝힌 종료 시각이 지났거나, 원/달러가 고정 환율과 20% 넘게 다르면 쓰지 않는다.
 *   <li>공급원이 없으면(꺼져 있으면) 부르지 않고 고정 환율만 쓴다.
 * </ul>
 */
@Component
public class LiveFxRates implements DisposableBean {
  static final long TTL_HOURS = 12;
  static final Duration TTL = Duration.ofHours(TTL_HOURS);
  static final Duration RETRY = Duration.ofMinutes(30);
  static final Duration MAX_AGE = Duration.ofDays(4);
  static final Duration MAX_FUTURE = Duration.ofDays(1);
  static final BigDecimal BAND = new BigDecimal("0.20");

  private static final Logger log = LoggerFactory.getLogger(LiveFxRates.class);

  private final List<Source> sources;
  private final Map<String, BigDecimal> fixed;
  private final Clock clock;
  private final Executor executor;
  private final AtomicBoolean refreshing = new AtomicBoolean();
  private final Object lock = new Object();

  private volatile FxSnapshot snapshot;

  @Autowired
  public LiveFxRates(FxRateClients clients, TrupassProperties properties, Clock clock) {
    this(clients.inOrder(), properties.search().krwRates(), clock, virtualThreadExecutor());
  }

  LiveFxRates(
      List<FxRateClient> clients, Map<String, BigDecimal> fixed, Clock clock, Executor executor) {
    this.snapshot = FxSnapshot.fixed(fixed);
    this.fixed = Map.copyOf(fixed);
    this.sources = clients.stream().map(Source::new).toList();
    this.clock = clock;
    this.executor = executor;
  }

  private static SimpleAsyncTaskExecutor virtualThreadExecutor() {
    SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("fx-");
    executor.setVirtualThreads(true);
    return executor;
  }

  @EventListener(ApplicationReadyEvent.class)
  void onReady() {
    refreshIfDue();
  }

  /** 받을 때가 된 공급원이 있으면 따로 받아 오게 하고 바로 돌아온다. 이미 받는 중이면 또 부르지 않는다. */
  void refreshIfDue() {
    if (sources.isEmpty() || !anyDue(clock.instant())) {
      return;
    }
    if (!refreshing.compareAndSet(false, true)) {
      return;
    }
    try {
      executor.execute(this::refresh);
    } catch (RejectedExecutionException e) {
      refreshing.set(false);
      log.info("fx refresh not started: {}", e.getClass().getSimpleName());
    }
  }

  /** 받을 때가 된 공급원을 차례로 부르고 환율을 다시 만든다. 이 스레드에서 끝까지 돈다(테스트에서 직접 부른다). */
  void refresh() {
    try {
      Instant now = clock.instant();
      for (Source source : sources) {
        boolean due;
        synchronized (lock) {
          due = source.dueAt(now);
        }
        if (!due) {
          continue;
        }
        FxClientResDTO.UsdRates table = fetch(source.client);
        synchronized (lock) {
          if (table != null && acceptable(table, now)) {
            source.kept = table;
            source.nextAttemptAt = now.plus(TTL);
            // 다음 공급원을 기다리는 동안에도 current()가 새 표 기준 값을 주게 바로 다시 만든다.
            rebuild(now);
          } else {
            source.nextAttemptAt = now.plus(RETRY);
            log.info("fx source unavailable: {}", source.client.source());
          }
        }
      }
      FxSnapshot built = rebuild(now);
      log.info(
          "fx rates refreshed: sources={} krwPerUsd={}",
          built.sources(),
          built.rate("USD").map(BigDecimal::toPlainString).orElse(null));
    } finally {
      refreshing.set(false);
    }
  }

  /** 지금 쓸 환율. 기다리지 않는다. 가지고 있던 표가 그 사이 만료됐으면 남은 것으로 다시 만든다. */
  FxSnapshot current() {
    refreshIfDue();
    Instant now = clock.instant();
    boolean expired;
    synchronized (lock) {
      expired =
          sources.stream().anyMatch(source -> source.kept != null && expired(source.kept, now));
    }
    return expired ? rebuild(now) : snapshot;
  }

  @Override
  public void destroy() throws Exception {
    if (executor instanceof AutoCloseable closeable) {
      closeable.close();
    }
  }

  private boolean anyDue(Instant now) {
    synchronized (lock) {
      return sources.stream().anyMatch(source -> source.dueAt(now));
    }
  }

  private FxSnapshot rebuild(Instant now) {
    synchronized (lock) {
      List<FxClientResDTO.UsdRates> tables = new ArrayList<>();
      for (Source source : sources) {
        if (source.kept != null && expired(source.kept, now)) {
          source.kept = null;
        }
        if (source.kept != null) {
          tables.add(source.kept);
        }
      }
      FxSnapshot built = FxSnapshot.build(tables, fixed, now);
      snapshot = built;
      return built;
    }
  }

  private static FxClientResDTO.UsdRates fetch(FxRateClient client) {
    try {
      Optional<FxClientResDTO.UsdRates> latest = client.latest();
      return latest == null ? null : latest.orElse(null);
    } catch (RuntimeException e) {
      return null;
    }
  }

  private boolean acceptable(FxClientResDTO.UsdRates table, Instant now) {
    if (table.asOf() == null
        || table.asOf().isBefore(now.minus(MAX_AGE))
        || table.asOf().isAfter(now.plus(MAX_FUTURE))) {
      return false;
    }
    if (table.endOfLife() != null && !table.endOfLife().isAfter(now)) {
      return false;
    }
    BigDecimal krw = table.unitsPerUsd().get("KRW");
    if (krw == null || krw.signum() <= 0) {
      return false;
    }
    BigDecimal fixedUsd = fixed.get("USD");
    if (fixedUsd == null) {
      return true;
    }
    BigDecimal usd = table.unitsPerUsd().getOrDefault("USD", BigDecimal.ONE);
    if (usd.signum() <= 0) {
      return false;
    }
    BigDecimal krwPerUsd = krw.divide(usd, MathContext.DECIMAL64);
    BigDecimal low = fixedUsd.multiply(BigDecimal.ONE.subtract(BAND));
    BigDecimal high = fixedUsd.multiply(BigDecimal.ONE.add(BAND));
    return krwPerUsd.compareTo(low) >= 0 && krwPerUsd.compareTo(high) <= 0;
  }

  private static boolean expired(FxClientResDTO.UsdRates table, Instant now) {
    return table.asOf().isBefore(now.minus(MAX_AGE))
        || (table.endOfLife() != null && !table.endOfLife().isAfter(now));
  }

  /** 공급원 하나의 상태. {@code lock} 안에서만 읽고 쓴다. */
  private static final class Source {
    private final FxRateClient client;
    private FxClientResDTO.UsdRates kept;
    private Instant nextAttemptAt = Instant.MIN;

    private Source(FxRateClient client) {
      this.client = client;
    }

    private boolean dueAt(Instant now) {
      return !nextAttemptAt.isAfter(now);
    }
  }
}
