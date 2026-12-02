package com.trupass.core.domain.place.service;

import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.entity.PlaceRecommendationItem;
import com.trupass.core.domain.place.entity.PlaceRecommendationReview;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 이미지 검색으로 대표 사진을 못 찾은 추천 장소의 사진을 지도 서비스(Google Places)에서 찾는다. 응답을 만들 때마다 부르고, 결과는 화면에만 낸다.
 *
 * <ul>
 *   <li>찾은 사진은 <b>DB에 저장하지 않는다</b>(Google 약관상 사진 이름 · 주소는 저장하면 안 된다). 이 객체의 메모리에만 잠깐 둔다: 찾은 사진은
 *       {@code photo-ttl}(기본 10분), 사진이 없는 장소는 {@code miss-ttl}(기본 6시간), 실패는 1분.
 *   <li>사진 주소를 받는 호출은 유료다. 사진도 후기 썸네일도 없는 장소만, 한 응답에 {@value #MAX_PLACES}곳까지만 찾는다. 같은 장소를 동시에 찾아도 한
 *       번만 부른다.
 *   <li><b>예외를 던지지 않는다.</b> 꺼짐 · 못 찾음 · 한도 초과 · 오류 · 기한 초과 모두 그 장소를 빼고 준다. 사진 때문에 응답이 실패하면 안 된다.
 *   <li>전체 기한({@code timeout}, 기본 3초)을 넘으면 그때까지 찾은 사진만 준다. 늦게 끝난 조회는 메모리에 남아 다음 응답에 쓰인다.
 * </ul>
 *
 * <p>외부 호출이라 트랜잭션 밖에서 부른다(규칙 6).
 */
@Component
class PlaceMapPhotoFinder {
  static final int MAX_PLACES = 10;
  static final Duration FAILURE_TTL = Duration.ofMinutes(1);
  static final int MAX_REMEMBERED = 2_000;
  private static final Logger log = LoggerFactory.getLogger(PlaceMapPhotoFinder.class);

  /**
   * 지도 서비스에서 찾은 장소 사진.
   *
   * @param photoUrl 사진 주소(https).
   * @param pageUrl 지도 서비스의 그 사진 주소. 없으면 {@code null}이고 장소의 지도 링크를 대신 쓴다.
   * @param author 사진을 올린 사람 이름. 없으면 {@code null}.
   */
  record MapPhoto(String photoUrl, String pageUrl, String author) {}

  /** 메모리에 둔 조회 결과. {@code photo}가 null이면 사진이 없거나 실패한 장소다. */
  private record Remembered(MapPhoto photo, Instant expiresAt) {}

  private record Target(Long itemId, String key, String name, double latitude, double longitude) {}

  private final ConcurrentHashMap<String, Remembered> remembered = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, CompletableFuture<Remembered>> inFlight =
      new ConcurrentHashMap<>();
  private final PlaceMapPhotoClient client;
  private final TrupassProperties.GooglePhoto config;
  private final Clock clock;
  private final int maxRemembered;

  @Autowired
  PlaceMapPhotoFinder(PlaceMapPhotoClient client, TrupassProperties properties, Clock clock) {
    this(client, properties.places().googlePhoto(), clock, MAX_REMEMBERED);
  }

  /**
   * @param maxRemembered 메모리에 둘 결과 수의 상한.
   */
  PlaceMapPhotoFinder(
      PlaceMapPhotoClient client,
      TrupassProperties.GooglePhoto config,
      Clock clock,
      int maxRemembered) {
    this.client = client;
    this.config = config;
    this.clock = clock;
    this.maxRemembered = maxRemembered;
  }

  /**
   * 사진이 없는 장소의 지도 서비스 사진. 열쇠는 저장한 항목 id이고, 못 찾은 장소는 들어 있지 않다. 꺼져 있으면 아무것도 부르지 않고 빈 Map이다.
   *
   * <p>사진({@code photoUrl}, {@code photoThumbnailUrl})도 썸네일 있는 후기도 없는 장소만 찾는다(화면이 후기 썸네일을 대신 보여 주므로
   * 그런 장소에는 유료 호출을 쓰지 않는다).
   */
  Map<Long, MapPhoto> find(PlaceRecommendationStore.Loaded loaded) {
    try {
      if (loaded == null || !on()) {
        return Map.of();
      }
      List<Target> targets = targets(loaded);
      return targets.isEmpty() ? Map.of() : lookUp(targets);
    } catch (RuntimeException e) {
      log.warn("map photo lookup failed: {}", e.getClass().getSimpleName());
      return Map.of();
    }
  }

  private boolean on() {
    return config != null && config.enabled() && config.monthlyLimit() > 0 && client.enabled();
  }

  private static List<Target> targets(PlaceRecommendationStore.Loaded loaded) {
    List<Target> targets = new ArrayList<>();
    for (PlaceRecommendationItem item : loaded.items()) {
      if (targets.size() >= MAX_PLACES) {
        break;
      }
      if (item.getId() == null
          || item.getPhotoUrl() != null
          || item.getPhotoThumbnailUrl() != null
          || hasReviewThumbnail(loaded.reviews().get(item.getId()))) {
        continue;
      }
      String name = item.getName();
      double latitude = item.getLatitude();
      double longitude = item.getLongitude();
      if (name == null
          || name.isBlank()
          || !Double.isFinite(latitude)
          || !Double.isFinite(longitude)
          || (latitude == 0 && longitude == 0)) {
        continue;
      }
      targets.add(
          new Target(item.getId(), key(name, latitude, longitude), name, latitude, longitude));
    }
    return targets;
  }

  private static boolean hasReviewThumbnail(List<PlaceRecommendationReview> reviews) {
    return reviews != null && reviews.stream().anyMatch(review -> review.getThumbnailUrl() != null);
  }

  /** 메모리 열쇠. 같은 장소는 추천이 달라도(항목 id가 달라도) 같은 결과를 쓴다. 장소 ID를 못 찾은 결과도 기억하려고 장소 ID 대신 이름과 좌표로 만든다. */
  static String key(String name, double latitude, double longitude) {
    return name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT)
        + "|"
        + String.format(Locale.ROOT, "%.5f,%.5f", latitude, longitude);
  }

  private Map<Long, MapPhoto> lookUp(List<Target> targets) {
    Instant now = clock.instant();
    Map<Long, MapPhoto> found = new LinkedHashMap<>();
    Map<Long, CompletableFuture<Remembered>> pending = new LinkedHashMap<>();
    for (Target target : targets) {
      Remembered known = remembered.get(target.key());
      if (known != null && now.isBefore(known.expiresAt())) {
        if (known.photo() != null) {
          found.put(target.itemId(), known.photo());
        }
        continue;
      }
      pending.put(target.itemId(), start(target));
    }
    if (pending.isEmpty()) {
      return found;
    }
    try {
      CompletableFuture.allOf(pending.values().toArray(CompletableFuture[]::new))
          .get(Math.max(config.timeout().toMillis(), 0), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      // 끝난 것만 준다. 나머지는 끝나면 메모리에 남아 다음 응답에 쓰인다.
      log.debug("map photo lookup deadline exceeded");
    } catch (ExecutionException e) {
      log.debug("map photo lookup failed: {}", e.getCause().getClass().getSimpleName());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    pending.forEach((itemId, future) -> {
      Remembered done = future.isCompletedExceptionally() ? null : future.getNow(null);
      if (done != null && done.photo() != null) {
        found.put(itemId, done.photo());
      }
    });
    return found;
  }

  /** 조회를 가상 스레드에서 시작한다. 같은 장소를 이미 찾고 있으면 그 조회를 같이 기다린다(유료 호출이 한 번만 나간다). */
  private CompletableFuture<Remembered> start(Target target) {
    CompletableFuture<Remembered> mine = new CompletableFuture<>();
    CompletableFuture<Remembered> existing = inFlight.putIfAbsent(target.key(), mine);
    if (existing != null) {
      return existing;
    }
    try {
      Thread.startVirtualThread(() -> run(target, mine));
    } catch (RuntimeException | Error e) {
      inFlight.remove(target.key(), mine);
      mine.complete(failed());
    }
    return mine;
  }

  private void run(Target target, CompletableFuture<Remembered> mine) {
    Remembered result = null;
    try {
      // 앞선 조회가 방금 끝났을 수 있어 한 번 더 본다.
      Remembered known = remembered.get(target.key());
      if (known != null && clock.instant().isBefore(known.expiresAt())) {
        result = known;
      } else {
        result = fetch(target);
        remember(target.key(), result);
      }
    } catch (RuntimeException | Error e) {
      log.debug("map photo lookup failed: {}", e.getClass().getSimpleName());
    } finally {
      // 메모리에 넣은 뒤에 빼야, 그 사이에 온 요청이 다시 부르지 않는다.
      inFlight.remove(target.key(), mine);
      mine.complete(result != null ? result : failed());
    }
  }

  /** 장소 ID → 첫 사진 → 사진 주소 순서로 부른다. 유료인 마지막 호출은 사진이 있다고 확인된 뒤에만 나간다. */
  private Remembered fetch(Target target) {
    try {
      Optional<String> placeId =
          client.placeId(target.name(), target.latitude(), target.longitude());
      if (placeId == null || placeId.isEmpty()) {
        return missing();
      }
      Optional<PlaceClientResDTO.MapPhotoRef> photo = client.firstPhoto(placeId.get());
      if (photo == null || photo.isEmpty()) {
        return missing();
      }
      Optional<String> photoUri = client.photoUri(photo.get().name(), config.maxWidthPx());
      if (photoUri == null || photoUri.isEmpty()) {
        return missing();
      }
      return new Remembered(
          new MapPhoto(photoUri.get(), photo.get().pageUrl(), photo.get().author()),
          clock.instant().plus(config.photoTtl()));
    } catch (GeneralException e) {
      log.debug("map photo lookup failed: {}", e.getErrorCode().getCode());
      return failed();
    } catch (RuntimeException e) {
      log.debug("map photo lookup failed: {}", e.getClass().getSimpleName());
      return failed();
    }
  }

  private Remembered missing() {
    return new Remembered(null, clock.instant().plus(config.missTtl()));
  }

  private Remembered failed() {
    return new Remembered(null, clock.instant().plus(FAILURE_TTL));
  }

  /**
   * 결과를 메모리에 둔다. 상한에 닿으면 만료된 것부터 지우고, 그래도 차 있으면 사진이 없는 결과 중 가장 먼저 만료될 것을 지운다. 사진이 있는 결과는 유료 호출로 얻은
   * 것이라, 사진 없는 결과가 하나도 없을 때만 지운다(사진 없는 결과는 오래 남아서, 만료 시각만 보면 방금 얻은 사진이 먼저 지워진다).
   */
  private void remember(String key, Remembered result) {
    if (remembered.size() >= maxRemembered && !remembered.containsKey(key)) {
      synchronized (remembered) {
        Instant now = clock.instant();
        remembered.values().removeIf(entry -> !now.isBefore(entry.expiresAt()));
        while (remembered.size() >= maxRemembered) {
          Optional<String> oldest = firstToExpire(true).or(() -> firstToExpire(false));
          if (oldest.isEmpty()) {
            break;
          }
          remembered.remove(oldest.get());
        }
      }
    }
    remembered.put(key, result);
  }

  private Optional<String> firstToExpire(boolean withoutPhotoOnly) {
    return remembered.entrySet().stream()
        .filter(entry -> !withoutPhotoOnly || entry.getValue().photo() == null)
        .min(Comparator.comparing(entry -> entry.getValue().expiresAt()))
        .map(Map.Entry::getKey);
  }
}
