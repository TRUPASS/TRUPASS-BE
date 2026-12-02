package com.trupass.core.domain.place.client.google;

import com.trupass.core.domain.place.client.PlaceMapPhotoClient;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.client.paid.PaidCallGate;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;

/**
 * Google 장소 사진 호출을 캐시 · 한도로 감싼다.
 *
 * <ul>
 *   <li>장소 ID({@link #placeId})는 DB에 캐시한다(공급사 {@code google_place_ids}, 기본 30일). 못 찾은 결과도 저장해 같은
 *       장소를 다시 찾지 않는다. 저장하는 것은 ID 문자열뿐이다(Google 약관이 장소 ID는 오래 저장해도 되게 한다).
 *   <li>사진 정보({@link #firstPhoto})는 무료라 그대로 넘긴다. 저장하지 않는다.
 *   <li>사진 주소({@link #photoUri})는 <b>유료</b>라 부르기 전에 월 · 일 한도(공급사 {@code google_place_photos})를 잡는다.
 *       한도가 찼거나 저장소가 실패했으면 부르지 않고 던진다. 주소는 저장하지 않는다(약관).
 * </ul>
 *
 * <p>저장소 실패 · 한도 초과 · 공급사 막힘으로 부르지 못했으면 못 찾은 것과 나누려고 {@code PLACE502_4}를 던진다.
 */
public final class PaidPlaceMapPhotoClient implements PlaceMapPhotoClient {
  /** 한도가 찼다는 경고를 다시 남기기까지의 간격. 응답마다 여러 장소가 걸려서 그대로 두면 같은 줄이 쏟아진다. */
  static final Duration LIMIT_WARN_INTERVAL = Duration.ofMinutes(10);

  private static final Logger log = LoggerFactory.getLogger(PaidPlaceMapPhotoClient.class);

  private final PlaceMapPhotoClient delegate;
  private final SearchProviderCallRepository repository;
  private final SearchProviderCallRepository.Policy photoPolicy;
  private final PaidCallGate<String> idGate;
  private final BooleanSupplier available;
  private final Clock clock;

  /** 한도 경고를 마지막으로 남긴 시각. null이면 아직 남기지 않았다. */
  private volatile Instant limitWarnedAt;

  /**
   * @param delegate 실제로 Google을 부르는 client.
   * @param idPolicy 장소 ID 캐시의 유효기간(한도는 두지 않는다).
   * @param photoPolicy 사진 주소(유료) 호출의 월 · 일 한도.
   * @param available 공급사를 지금 부를 수 있는지. false면 한도를 잡지 않는다.
   */
  public PaidPlaceMapPhotoClient(
      PlaceMapPhotoClient delegate,
      SearchProviderCallRepository repository,
      SearchProviderCallRepository.Policy idPolicy,
      SearchProviderCallRepository.Policy photoPolicy,
      BooleanSupplier available,
      Clock clock) {
    this.delegate = delegate;
    this.repository = repository;
    this.photoPolicy = photoPolicy;
    this.idGate =
        new PaidCallGate<>(
            repository, idPolicy, new TypeReference<List<String>>() {}, (id, at) -> id, available);
    this.available = available;
    this.clock = clock;
  }

  @Override
  public boolean enabled() {
    return delegate.enabled();
  }

  @Override
  public Optional<String> placeId(String name, double latitude, double longitude) {
    // 찾을 수 없는 입력은 캐시에 남기지 않는다(부르지도 않는다).
    if (GooglePlacePhotoClient.searchBody(name, latitude, longitude).isEmpty()) {
      return Optional.empty();
    }
    PaidCallGate.Result<String> found =
        idGate.fetch(
            canonical(name, latitude, longitude),
            true,
            () -> delegate.placeId(name, latitude, longitude).map(List::of).orElse(List.of()));
    if (found.skipped()) {
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    if (found.items().isEmpty()) {
      return Optional.empty();
    }
    // 저장한 값도 모양을 다시 본다(경로에 넣는 값이다).
    String id = found.items().getFirst();
    return GooglePlacePhotoClient.validPlaceId(id) ? Optional.of(id) : Optional.empty();
  }

  @Override
  public Optional<PlaceClientResDTO.MapPhotoRef> firstPhoto(String placeId) {
    return delegate.firstPhoto(placeId);
  }

  @Override
  public Optional<String> photoUri(String photoName, int maxWidthPx) {
    // 부를 수 없는 이름에 한도를 쓰지 않는다.
    if (!GooglePlacePhotoClient.validPhotoName(photoName)) {
      return Optional.empty();
    }
    if (!available.getAsBoolean()) {
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    Optional<SearchProviderCallRepository.Usage> usage;
    try {
      usage = repository.reserve(photoPolicy);
    } catch (RuntimeException e) {
      log.warn(
          "{} paid call skipped: call store failed ({})",
          photoPolicy.provider(),
          e.getClass().getSimpleName());
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    if (usage.isEmpty()) {
      warnLimitReached();
      throw new GeneralException(PlaceErrorCode.PHOTO_SEARCH_FAILED);
    }
    log.info(
        "{} paid call made (used month={} of {}, day={} of {})",
        photoPolicy.provider(),
        usage.get().monthly(),
        photoPolicy.monthlyLimit(),
        usage.get().daily(),
        photoPolicy.dailyLimit());
    return delegate.photoUri(photoName, maxWidthPx);
  }

  private void warnLimitReached() {
    Instant now = clock.instant();
    Instant last = limitWarnedAt;
    if (last != null && now.isBefore(last.plus(LIMIT_WARN_INTERVAL))) {
      return;
    }
    limitWarnedAt = now;
    log.warn(
        "{} paid call skipped: limit reached (month limit={}, day limit={})",
        photoPolicy.provider(),
        photoPolicy.monthlyLimit(),
        photoPolicy.dailyLimit());
  }

  /** 캐시 키에 쓰는 장소. 이름은 공백을 하나로 줄이고 소문자로 맞추고, 좌표는 소수 5자리(약 1m)로 맞춘다. */
  static String canonical(String name, double latitude, double longitude) {
    return "PID|"
        + name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT)
        + "|"
        + String.format(Locale.ROOT, "%.5f,%.5f", latitude, longitude);
  }
}
