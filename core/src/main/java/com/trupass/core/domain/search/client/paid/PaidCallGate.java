package com.trupass.core.domain.search.client.paid;

import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 유료 공급사 호출 앞의 캐시·한도·단일 호출. 같은 조건은 저장한 응답을 쓰고, 없을 때만 한도를 잡고 부른다.
 *
 * <p>장소 도메인의 client 구현체(Google 장소 ID 캐시)도 같이 쓰도록 클래스 · 생성자 · {@link #fetch} · {@link Result}만
 * public이다.
 */
public final class PaidCallGate<R> {
  /** 저장 형식 버전. 키 앞의 {@code "v1|"}에 들어 있어서 형식을 바꾸면 접두어를 올리고 옛 행은 그냥 빗나간다. */
  static final int PAYLOAD_VERSION = 1;

  private static final Logger log = LoggerFactory.getLogger(PaidCallGate.class);

  private final JsonMapper json =
      JsonMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
  private final ConcurrentHashMap<String, CompletableFuture<Result<R>>> inFlight =
      new ConcurrentHashMap<>();
  private final SearchProviderCallRepository repository;
  private final SearchProviderCallRepository.Policy policy;
  private final TypeReference<List<R>> type;
  private final BiFunction<R, Instant, R> stamp;
  private final BooleanSupplier available;

  /**
   * @param type 저장한 JSON 배열을 되살릴 타입.
   * @param stamp 캐시에서 꺼낸 offer에 조회 시각을 붙인다. offer가 가진 시각이 더 이르면 그대로 둔다.
   * @param available 공급사가 지금 부를 수 있는지(키·결제 오류로 꺼졌으면 false). false면 한도를 잡지 않는다.
   */
  public PaidCallGate(
      SearchProviderCallRepository repository,
      SearchProviderCallRepository.Policy policy,
      TypeReference<List<R>> type,
      BiFunction<R, Instant, R> stamp,
      BooleanSupplier available) {
    this.repository = repository;
    this.policy = policy;
    this.type = type;
    this.stamp = stamp;
    this.available = available;
  }

  /** SHA-256("v1|" + canonical)의 소문자 hex 64자. */
  static String requestKey(String canonical) {
    try {
      MessageDigest sha = MessageDigest.getInstance("SHA-256");
      byte[] digest =
          sha.digest(("v" + PAYLOAD_VERSION + "|" + canonical).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  /**
   * 저장한 응답이 있으면 그것을, 없고 요청한 날짜면 한도를 잡고 공급사를 불러 준다. 저장소가 실패하거나 한도가 찼으면 부르지 않고 빈 목록이다. 공급사가 실패하면 그
   * 예외를 그대로 던지고 아무것도 저장하지 않는다.
   */
  List<R> search(
      String canonical,
      boolean requestedDates,
      @Nullable Instant freshSince,
      Supplier<List<R>> call) {
    return fetch(canonical, requestedDates, freshSince, call).items();
  }

  /**
   * 받은 목록과 부르지 못했는지. {@code skipped}는 저장소 실패·한도 초과·공급사 꺼짐처럼 캐시도 공급사도 답하지 못해 빈 목록인 경우이고, 저장한 빈 결과나
   * 공급사가 준 빈 결과는 {@code skipped}가 아니다.
   */
  public record Result<T>(List<T> items, boolean skipped) {
    static <T> Result<T> found(List<T> items) {
      return new Result<>(items, false);
    }

    static <T> Result<T> notCalled() {
      return new Result<>(List.of(), true);
    }
  }

  /** {@link #search}와 같지만 부르지 못해 빈 목록인지를 함께 준다(위치 검색이 일시 실패와 못 찾음을 나눈다). */
  public Result<R> fetch(String canonical, boolean requestedDates, Supplier<List<R>> call) {
    return fetch(canonical, requestedDates, null, call);
  }

  /** {@code freshSince}보다 먼저 저장한 응답은 없는 것으로 본다. */
  private Result<R> fetch(
      String canonical,
      boolean requestedDates,
      @Nullable Instant freshSince,
      Supplier<List<R>> call) {
    String name = policy.provider();
    String key = requestKey(canonical);
    String shortKey = key.substring(0, 12);

    Lookup<R> first = lookup(name, key, shortKey, freshSince);
    if (first.failed()) {
      return Result.notCalled();
    }
    if (first.hit() != null) {
      return Result.found(first.hit());
    }
    if (!requestedDates) {
      log.debug("{} paid call skipped: not requested dates", name);
      return Result.notCalled();
    }

    // 새 가격이 필요한 조회가 옛 응답을 돌려줄 조회에 얹히지 않게 기준까지 같은 것만 묶는다.
    String flight = key + "|" + freshSince;
    CompletableFuture<Result<R>> mine = new CompletableFuture<>();
    CompletableFuture<Result<R>> existing = inFlight.putIfAbsent(flight, mine);
    if (existing != null) {
      try {
        return existing.join();
      } catch (CompletionException e) {
        if (e.getCause() instanceof RuntimeException cause) {
          throw cause;
        }
        throw e;
      }
    }

    try {
      // 앞선 호출이 방금 저장했을 수 있어 한 번 더 본다.
      Lookup<R> again = lookup(name, key, shortKey, freshSince);
      if (again.failed()) {
        return finish(mine, Result.notCalled());
      }
      if (again.hit() != null) {
        return finish(mine, Result.found(again.hit()));
      }
      if (!available.getAsBoolean()) {
        return finish(mine, Result.notCalled());
      }

      Optional<SearchProviderCallRepository.Usage> usage;
      try {
        usage = repository.reserve(policy);
      } catch (RuntimeException e) {
        log.warn(
            "{} paid call skipped: call store failed ({})", name, e.getClass().getSimpleName());
        return finish(mine, Result.notCalled());
      }
      if (usage.isEmpty()) {
        log.warn("{} paid call skipped: limit reached", name);
        return finish(mine, Result.notCalled());
      }

      List<R> result;
      try {
        result = List.copyOf(call.get());
      } catch (RuntimeException e) {
        mine.completeExceptionally(e);
        throw e;
      }
      SearchProviderCallRepository.Usage used = usage.get();
      log.info(
          "{} paid call made: {} -> {} offers (used total={} month={} day={} hour={})",
          name,
          shortKey,
          result.size(),
          used.total(),
          used.monthly(),
          used.daily(),
          used.hourly());

      try {
        repository.save(policy, key, json.writeValueAsString(result));
      } catch (RuntimeException e) {
        log.warn("{} response not cached: {}", name, e.getClass().getSimpleName());
      }
      return finish(mine, Result.found(result));
    } catch (RuntimeException | Error e) {
      // 위에서 끝내지 못한 경우(예상 밖 예외)에도 기다리는 쪽이 멈추지 않게 한다.
      mine.completeExceptionally(e);
      throw e;
    } finally {
      inFlight.remove(flight, mine);
    }
  }

  private static <T> Result<T> finish(CompletableFuture<Result<T>> mine, Result<T> result) {
    mine.complete(result);
    return result;
  }

  /** 캐시 조회 결과. 저장소가 실패했으면 failed, 쓸 만한 응답이 있으면 hit(조회 시각을 붙인 목록)이다. */
  private record Lookup<T>(boolean failed, List<T> hit) {}

  private Lookup<R> lookup(String name, String key, String shortKey, @Nullable Instant freshSince) {
    Optional<SearchProviderCallRepository.CachedResponse> cached;
    try {
      cached = repository.find(policy, key);
    } catch (RuntimeException e) {
      log.warn("{} paid call skipped: call store failed ({})", name, e.getClass().getSimpleName());
      return new Lookup<>(true, null);
    }
    if (cached.isEmpty() || (freshSince != null && cached.get().fetchedAt().isBefore(freshSince))) {
      return new Lookup<>(false, null);
    }
    List<R> items;
    try {
      items = json.readValue(cached.get().payload(), type);
    } catch (RuntimeException e) {
      log.warn("{} cached response unreadable; treating as miss", name);
      return new Lookup<>(false, null);
    }
    Instant fetchedAt = cached.get().fetchedAt();
    List<R> stamped = new ArrayList<>(items == null ? 0 : items.size());
    if (items != null) {
      for (R item : items) {
        stamped.add(stamp.apply(item, fetchedAt));
      }
    }
    log.info(
        "{} cache hit: {} -> {} offers fetched at {}", name, shortKey, stamped.size(), fetchedAt);
    return new Lookup<>(false, List.copyOf(stamped));
  }
}
