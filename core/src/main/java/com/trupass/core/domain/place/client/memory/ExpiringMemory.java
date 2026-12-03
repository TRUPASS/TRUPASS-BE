package com.trupass.core.domain.place.client.memory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 만료 시각이 있는 작은 메모리. 외부 검색 결과를 서버 메모리에만 정해진 시간 동안 두고 다시 쓰는 데 쓴다(DB에 저장하지 않는다. 서버를 다시 띄우면 비워진다).
 *
 * <ul>
 *   <li>값을 얻는 일({@code loader})은 <b>부른 스레드에서</b> 돈다. 새 스레드를 만들지 않는다.
 *   <li>같은 열쇠를 동시에 찾으면 한 번만 돌고 나머지는 그 결과를 같이 기다린다.
 *   <li>실패(예외)와 {@code null}은 기억하지 않는다. 예외는 부른 쪽과 같이 기다리던 쪽 모두에게 그대로 나간다.
 *   <li>건수 상한에 닿으면 만료된 것을 먼저 지우고, 그래도 차 있으면 가장 먼저 만료될 것을 지운다.
 * </ul>
 *
 * <p>스레드 안전하다. {@code loader} 안에서 같은 열쇠를 다시 찾으면 자기 결과를 기다리게 되므로 그렇게 쓰지 않는다.
 */
public final class ExpiringMemory<K, V> {

  private record Remembered<V>(V value, Instant expiresAt) {}

  /** 한 번 돈 조회의 결과. {@code failure}가 있으면 실패다. 예외를 future에 직접 담으면 감싸져 나가서 따로 담는다. */
  private record Outcome<V>(V value, Throwable failure) {}

  private final ConcurrentHashMap<K, Remembered<V>> remembered = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<K, CompletableFuture<Outcome<V>>> inFlight =
      new ConcurrentHashMap<>();
  private final Clock clock;
  private final int maxEntries;

  /**
   * @param maxEntries 메모리에 둘 값 수의 상한. 0 이하면 아무것도 기억하지 않는다.
   */
  public ExpiringMemory(Clock clock, int maxEntries) {
    this.clock = clock;
    this.maxEntries = maxEntries;
  }

  /**
   * 만료되지 않은 값이 있으면 그 값을 주고, 없으면 {@code loader}로 얻어 기억한다.
   *
   * @param loader 값을 얻는 일. 예외를 던지면 기억하지 않고 그 예외를 그대로 던진다. {@code null}을 주면 기억하지 않고 {@code null}을
   *     준다.
   * @param ttlOf 얻은 값을 둘 시간. 0 이하이거나 {@code null}이면 기억하지 않는다.
   */
  public V get(K key, Supplier<V> loader, Function<V, Duration> ttlOf) {
    Remembered<V> known = fresh(key);
    if (known != null) {
      return known.value();
    }
    CompletableFuture<Outcome<V>> mine = new CompletableFuture<>();
    CompletableFuture<Outcome<V>> existing = inFlight.putIfAbsent(key, mine);
    if (existing != null) {
      return unwrap(existing.join());
    }
    Outcome<V> outcome;
    try {
      // 앞선 조회가 방금 끝났을 수 있어 한 번 더 본다.
      known = fresh(key);
      outcome = new Outcome<>(known != null ? known.value() : load(key, loader, ttlOf), null);
    } catch (Throwable e) {
      // 무엇이 나오든 받아서 아래에서 inFlight를 비운다. 남겨 두면 같은 열쇠를 찾는 쪽이 끝없이 기다린다.
      outcome = new Outcome<>(null, e);
    }
    // 메모리에 넣은 뒤에 빼야, 그 사이에 온 요청이 다시 부르지 않는다.
    inFlight.remove(key, mine);
    mine.complete(outcome);
    return unwrap(outcome);
  }

  private Remembered<V> fresh(K key) {
    Remembered<V> known = remembered.get(key);
    return known != null && clock.instant().isBefore(known.expiresAt()) ? known : null;
  }

  private V load(K key, Supplier<V> loader, Function<V, Duration> ttlOf) {
    V value = loader.get();
    if (value == null) {
      return null;
    }
    Duration ttl = ttlOf.apply(value);
    if (ttl != null && ttl.isPositive()) {
      remember(key, new Remembered<>(value, clock.instant().plus(ttl)));
    }
    return value;
  }

  private static <V> V unwrap(Outcome<V> outcome) {
    if (outcome.failure() != null) {
      throw ExpiringMemory.<RuntimeException>rethrow(outcome.failure());
    }
    return outcome.value();
  }

  /** 받은 예외를 감싸지 않고 그대로 던진다. {@code loader}가 선언 없이 던진 checked 예외도 타입이 유지된다. */
  @SuppressWarnings("unchecked")
  private static <E extends Throwable> E rethrow(Throwable failure) throws E {
    throw (E) failure;
  }

  /** 값을 메모리에 둔다. 상한에 닿으면 만료된 것부터 지우고, 그래도 차 있으면 가장 먼저 만료될 것을 지운다. */
  private void remember(K key, Remembered<V> entry) {
    if (maxEntries <= 0) {
      return;
    }
    synchronized (remembered) {
      if (remembered.size() >= maxEntries && !remembered.containsKey(key)) {
        Instant now = clock.instant();
        remembered.values().removeIf(old -> !now.isBefore(old.expiresAt()));
        while (remembered.size() >= maxEntries) {
          K first =
              remembered.entrySet().stream()
                  .min(Comparator.comparing(old -> old.getValue().expiresAt()))
                  .map(Map.Entry::getKey)
                  .orElse(null);
          if (first == null) {
            break;
          }
          remembered.remove(first);
        }
      }
      remembered.put(key, entry);
    }
  }
}
