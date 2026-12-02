package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 패스키 등록 · 재확인 challenge를 Redis에 둔다. 사용자마다 종류별로 하나만 두고(새로 받으면 덮어쓴다), 꺼낼 때 지운다(한 번만 쓴다).
 *
 * <ul>
 *   <li>{@code passkey:reg-challenge:{userId}} = 등록 challenge({@link Registration})
 *   <li>{@code passkey:stepup-challenge:{userId}} = 재확인 challenge({@link StepUp})
 * </ul>
 *
 * <p>TTL은 {@code trupass.passkey.challenge-ttl}이다.
 *
 * <p>이 저장소의 다른 Redis 사용처(access token 폐기 기록 등)는 Redis 장애 때 요청을 통과시키지만(fail-open), 여기는 반대로 닫는다. 읽기 ·
 * 쓰기에서 Redis가 실패하면 {@code PASSKEY503_1}로 거절한다. challenge를 확인하지 못한 채 통과시키면 본인 재확인 자체가 없는 것과 같기 때문이다.
 * challenge 값은 로그에 남기지 않는다.
 */
@Component
public class PasskeyChallengeStore {
  private static final Logger log = LoggerFactory.getLogger(PasskeyChallengeStore.class);
  private static final String REGISTRATION_PREFIX = "passkey:reg-challenge:";
  private static final String STEP_UP_PREFIX = "passkey:stepup-challenge:";
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final StringRedisTemplate redis;
  private final Duration ttl;

  public PasskeyChallengeStore(StringRedisTemplate redis, TrupassProperties properties) {
    this.redis = redis;
    this.ttl = properties.passkey().challengeTtl();
  }

  /** 등록 challenge를 어떤 관문으로 받았는지. */
  public enum Gate {
    /** 패스키가 없는 사용자가 검증된 최근 로그인으로 받았다. 첫 패스키만 만들 수 있다. */
    RECENT_LOGIN,
    /** 기존 패스키로 재확인하고 받았다. */
    STEP_UP
  }

  /**
   * 등록 challenge.
   *
   * @param challenge base64url challenge
   * @param userHandle base64url user handle(WebAuthn user.id)
   * @param sessionId challenge를 받은 세션의 식별자(access token의 {@code sid})
   * @param gate 통과한 관문
   */
  public record Registration(String challenge, String userHandle, String sessionId, Gate gate) {}

  /**
   * 재확인 challenge.
   *
   * @param challenge base64url challenge
   * @param action 재확인하려는 동작
   * @param targetId 동작 대상의 id. 대상이 없는 동작이면 null
   * @param sessionId challenge를 받은 세션의 식별자(access token의 {@code sid})
   */
  public record StepUp(
      String challenge, StepUpAction action, @Nullable String targetId, String sessionId) {}

  public void saveRegistration(Long userId, Registration registration) {
    save(registrationKey(userId), registration, userId);
  }

  /** 등록 challenge를 꺼내고 지운다. 없으면(만료 · 이미 씀) 비어 있다. */
  public Optional<Registration> takeRegistration(Long userId) {
    return take(registrationKey(userId), Registration.class, userId)
        .filter(r ->
            r.challenge() != null
                && r.userHandle() != null
                && r.sessionId() != null
                && r.gate() != null);
  }

  public void saveStepUp(Long userId, StepUp stepUp) {
    save(stepUpKey(userId), stepUp, userId);
  }

  /** 재확인 challenge를 꺼내고 지운다. 없으면(만료 · 이미 씀) 비어 있다. */
  public Optional<StepUp> takeStepUp(Long userId) {
    return take(stepUpKey(userId), StepUp.class, userId)
        .filter(s -> s.challenge() != null && s.action() != null && s.sessionId() != null);
  }

  /** 이 사용자의 challenge를 모두 지운다. 실패해도 넘어간다(TTL이 어차피 지운다). */
  public void discardAll(Long userId) {
    try {
      redis.delete(List.of(registrationKey(userId), stepUpKey(userId)));
    } catch (DataAccessException e) {
      log.warn("패스키 challenge를 Redis에서 지우지 못했다. TTL로 사라진다. userId={}", userId, e);
    }
  }

  public Duration ttl() {
    return ttl;
  }

  private void save(String key, Object value, Long userId) {
    try {
      redis.opsForValue().set(key, MAPPER.writeValueAsString(value), ttl);
    } catch (DataAccessException e) {
      log.error("패스키 challenge를 Redis에 쓰지 못했다. 요청을 거절한다. userId={}", userId, e);
      throw new GeneralException(PasskeyErrorCode.STORE_UNAVAILABLE, e);
    }
  }

  private <T> Optional<T> take(String key, Class<T> type, Long userId) {
    String value;
    try {
      value = redis.opsForValue().getAndDelete(key);
    } catch (DataAccessException e) {
      log.error("패스키 challenge를 Redis에서 읽지 못했다. 요청을 거절한다. userId={}", userId, e);
      throw new GeneralException(PasskeyErrorCode.STORE_UNAVAILABLE, e);
    }
    if (value == null) {
      return Optional.empty();
    }
    try {
      return Optional.ofNullable(MAPPER.readValue(value, type));
    } catch (JacksonException e) {
      // 값은 남기지 않는다(challenge가 들어 있다).
      log.warn("패스키 challenge 기록을 해석하지 못했다. 없는 것으로 본다. userId={}", userId);
      return Optional.empty();
    }
  }

  /**
   * 저장해 둔 challenge 문자열을 바이트로 되돌린다. 우리가 만든 값이라 깨질 일이 없지만, 깨져 있으면 없는 것으로 본다({@code PASSKEY400_1}).
   */
  static byte[] challengeBytes(String challenge) {
    try {
      return Base64Url.decode(challenge);
    } catch (IllegalArgumentException e) {
      throw new GeneralException(PasskeyErrorCode.CHALLENGE_NOT_FOUND);
    }
  }

  static String registrationKey(Long userId) {
    return REGISTRATION_PREFIX + userId;
  }

  static String stepUpKey(Long userId) {
    return STEP_UP_PREFIX + userId;
  }
}
