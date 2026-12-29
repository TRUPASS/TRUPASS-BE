package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 자동 결제의 서명 요청을 Redis에 잠깐 둔다. 종류마다 회원에 하나뿐이고, 새로 요청하면 덮어쓴다. 수명은 패스키 challenge와 같다. 꺼낼 때 지워서 두 번 쓸 수
 * 없다.
 */
@Component
class SigningRequestStore {
  private static final Logger log = LoggerFactory.getLogger(SigningRequestStore.class);
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final StringRedisTemplate redis;
  private final Duration ttl;

  SigningRequestStore(StringRedisTemplate redis, TrupassProperties properties) {
    this.redis = redis;
    this.ttl = properties.passkey().challengeTtl();
  }

  /**
   * @param sessionId 서명 준비를 한 로그인 세션. 켜는 것은 같은 세션에서만 받는다
   * @param signedPayload 서명할 원문
   * @param terms 원문에 적은 조건. 켤 때 이 값을 저장한다
   */
  record SigningRequest<T>(
      String signingRequestId, String sessionId, String signedPayload, T terms) {}

  void save(SignedKind kind, Long userId, SigningRequest<?> request) {
    try {
      redis.opsForValue().set(kind.redisPrefix() + userId, MAPPER.writeValueAsString(request), ttl);
    } catch (DataAccessException e) {
      log.error("auto payment signing request not saved: user={}", userId, e);
      throw new GeneralException(AutoPaymentErrorCode.SIGNING_STORE_UNAVAILABLE, e);
    }
  }

  /** 꺼내고 지운다. 없으면(만료 · 이미 씀 · 새 요청으로 덮임) 비어 있다. */
  <T> Optional<SigningRequest<T>> take(SignedKind kind, Long userId, Class<T> terms) {
    String value;
    try {
      value = redis.opsForValue().getAndDelete(kind.redisPrefix() + userId);
    } catch (DataAccessException e) {
      log.error("auto payment signing request not read: user={}", userId, e);
      throw new GeneralException(AutoPaymentErrorCode.SIGNING_STORE_UNAVAILABLE, e);
    }
    if (value == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          MAPPER.readValue(
              value, MAPPER.getTypeFactory().constructParametricType(SigningRequest.class, terms)));
    } catch (JacksonException e) {
      log.warn("auto payment signing request is not readable: user={}", userId);
      return Optional.empty();
    }
  }

  Duration ttl() {
    return ttl;
  }
}
