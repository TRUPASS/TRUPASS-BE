package com.trupass.core.domain.place.client.google;

import com.trupass.core.domain.place.client.PlaceClientErrors;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 저장하면 안 되는 유료 Google 호출(평점 · 도보 경로) 하나. 부르기 전에 월 · 일 한도를 잡고, 401·403·429를 받으면 한 시간 동안 부르지 않는다. 예외에
 * 원인을 싣지 않고 키를 남기지 않는다.
 */
final class GoogleMapsCall {
  static final Duration BLOCK_AFTER_DENIED = Duration.ofHours(1);
  static final Duration LIMIT_WARN_INTERVAL = Duration.ofMinutes(10);
  private static final Logger log = LoggerFactory.getLogger(GoogleMapsCall.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RestClient restClient;
  private final SearchProviderCallRepository repository;
  private final SearchProviderCallRepository.Policy policy;
  private final Clock clock;

  private volatile Instant blockedUntil;
  private volatile Instant limitWarnedAt;

  GoogleMapsCall(
      RestClient restClient,
      SearchProviderCallRepository repository,
      SearchProviderCallRepository.Policy policy,
      Clock clock) {
    this.restClient = restClient;
    this.repository = repository;
    this.policy = policy;
    this.clock = clock;
  }

  /**
   * @return 없는 자원(404)이면 빈 값
   * @throws GeneralException 막혀 있거나 한도가 찼거나 호출이 실패하면 {@code PLACE502_5}, 시간을 넘기면 {@code PLACE504_1}
   */
  <T> Optional<T> run(Class<T> type, Function<RestClient, byte[]> request) {
    Instant until = blockedUntil;
    if (until != null && clock.instant().isBefore(until)) {
      throw new GeneralException(PlaceErrorCode.MAP_INFO_FAILED);
    }
    reserve();
    byte[] body;
    try {
      body = request.apply(restClient);
    } catch (RestClientResponseException e) {
      int status = e.getStatusCode().value();
      if (status == 404) {
        return Optional.empty();
      }
      if (status == 401 || status == 403 || status == 429) {
        blockedUntil = clock.instant().plus(BLOCK_AFTER_DENIED);
        log.warn("{} denied: status={}; blocked until {}", policy.provider(), status, blockedUntil);
      } else {
        log.warn("{} failed: status={}", policy.provider(), status);
      }
      throw new GeneralException(PlaceErrorCode.MAP_INFO_FAILED);
    } catch (RestClientException e) {
      boolean timeout = PlaceClientErrors.isTimeout(e);
      log.warn("{} {}", policy.provider(), timeout ? "timed out" : "failed");
      throw new GeneralException(
          timeout ? PlaceErrorCode.SEARCH_TIMEOUT : PlaceErrorCode.MAP_INFO_FAILED);
    }
    try {
      T response = body == null || body.length == 0 ? null : JSON.readValue(body, type);
      if (response != null) {
        return Optional.of(response);
      }
    } catch (JacksonException e) {
      // 아래에서 같이 다룬다. 원인에 응답 본문이 섞일 수 있어 남기지 않는다.
    }
    log.warn("{} response unreadable", policy.provider());
    throw new GeneralException(PlaceErrorCode.MAP_INFO_FAILED);
  }

  private void reserve() {
    boolean reserved;
    try {
      reserved = repository.reserve(policy).isPresent();
    } catch (RuntimeException e) {
      log.warn(
          "{} skipped: call store failed ({})", policy.provider(), e.getClass().getSimpleName());
      throw new GeneralException(PlaceErrorCode.MAP_INFO_FAILED);
    }
    if (!reserved) {
      Instant now = clock.instant();
      Instant last = limitWarnedAt;
      if (last == null || !now.isBefore(last.plus(LIMIT_WARN_INTERVAL))) {
        limitWarnedAt = now;
        log.warn(
            "{} skipped: limit reached (month limit={}, day limit={})",
            policy.provider(),
            policy.monthlyLimit(),
            policy.dailyLimit());
      }
      throw new GeneralException(PlaceErrorCode.MAP_INFO_FAILED);
    }
  }
}
