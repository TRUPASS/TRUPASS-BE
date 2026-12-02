package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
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
 * 재확인 토큰을 Redis에 둔다. 패스키 재확인에 성공하면 발급하고, 민감 동작 요청이 가져오면 꺼내면서 지운다(한 번만 쓴다).
 *
 * <p>{@code passkey:stepup-token:{sha256hex(token)}} = 무엇을 승인했는지({@link Grant}). TTL은 {@code
 * trupass.passkey.step-up-token-ttl}이다. 토큰은 난수 32바이트의 base64url(43자)이고 Redis에는 SHA-256 해시로만 둔다.
 * Redis를 들여다봐도 토큰을 알 수 없다.
 *
 * <p>이 저장소의 다른 Redis 사용처(access token 폐기 기록 등)는 Redis 장애 때 요청을 통과시키지만(fail-open), 여기는 반대로 닫는다. 읽기 ·
 * 쓰기에서 Redis가 실패하면 {@code PASSKEY503_1}로 거절한다. 토큰을 확인하지 못한 채 통과시키면 재확인 없이 탈퇴 · 결제수단 변경이 되기 때문이다. 토큰
 * 값은 로그에 남기지 않는다.
 */
@Component
public class StepUpTokenStore {
  private static final Logger log = LoggerFactory.getLogger(StepUpTokenStore.class);
  private static final String KEY_PREFIX = "passkey:stepup-token:";
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final StringRedisTemplate redis;
  private final Duration ttl;

  public StepUpTokenStore(StringRedisTemplate redis, TrupassProperties properties) {
    this.redis = redis;
    this.ttl = properties.passkey().stepUpTokenTtl();
  }

  /**
   * 재확인 토큰이 승인한 내용.
   *
   * @param userId 재확인한 사용자
   * @param action 승인한 동작
   * @param targetId 동작 대상의 id. 대상이 없는 동작이면 null
   * @param sessionId 재확인한 세션의 식별자(access token의 {@code sid})
   * @param passkeyId 인증에 쓴 패스키({@code passkey_credentials.id})
   */
  public record Grant(
      Long userId,
      StepUpAction action,
      @Nullable String targetId,
      String sessionId,
      Long passkeyId) {}

  /** 토큰을 새로 만들어 저장하고 돌려준다. */
  public String issue(Grant grant) {
    String token = Base64Url.random32();
    try {
      redis.opsForValue().set(key(token), MAPPER.writeValueAsString(grant), ttl);
    } catch (DataAccessException e) {
      log.error("재확인 토큰을 Redis에 쓰지 못했다. 요청을 거절한다. userId={}", grant.userId(), e);
      throw new GeneralException(PasskeyErrorCode.STORE_UNAVAILABLE, e);
    }
    return token;
  }

  /** 토큰을 꺼내고 지운다. 없으면(만료 · 이미 씀 · 발급한 적 없음) 비어 있다. */
  public Optional<Grant> consume(String token) {
    String value;
    try {
      value = redis.opsForValue().getAndDelete(key(token));
    } catch (DataAccessException e) {
      log.error("재확인 토큰을 Redis에서 읽지 못했다. 요청을 거절한다.", e);
      throw new GeneralException(PasskeyErrorCode.STORE_UNAVAILABLE, e);
    }
    if (value == null) {
      return Optional.empty();
    }
    try {
      return Optional.ofNullable(MAPPER.readValue(value, Grant.class))
          .filter(g ->
              g.userId() != null
                  && g.action() != null
                  && g.sessionId() != null
                  && g.passkeyId() != null);
    } catch (JacksonException e) {
      log.warn("재확인 토큰 기록을 해석하지 못했다. 없는 것으로 본다.");
      return Optional.empty();
    }
  }

  public Duration ttl() {
    return ttl;
  }

  static String key(String token) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      return KEY_PREFIX + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }
}
