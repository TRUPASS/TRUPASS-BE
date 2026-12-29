package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.PriceWatchTerms;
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
 * 조건부 자동 결제의 서명 요청을 Redis에 잠깐 둔다. 회원마다 하나뿐이고, 새로 요청하면 덮어쓴다. 수명은 패스키 challenge와 같다. 꺼낼 때 지워서 두 번 쓸 수
 * 없다.
 */
@Component
class PriceWatchSigningRequestStore {
  private static final Logger log = LoggerFactory.getLogger(PriceWatchSigningRequestStore.class);
  private static final String PREFIX = "price-watch:signing:";
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final StringRedisTemplate redis;
  private final Duration ttl;

  PriceWatchSigningRequestStore(StringRedisTemplate redis, TrupassProperties properties) {
    this.redis = redis;
    this.ttl = properties.passkey().challengeTtl();
  }

  /**
   * @param sessionId 서명 준비를 한 로그인 세션. 거는 것은 같은 세션에서만 받는다
   * @param signedPayload 서명할 원문
   * @param terms 원문에 적은 조건. 걸 때 이 값을 저장한다
   */
  record SigningRequest(
      String signingRequestId, String sessionId, String signedPayload, PriceWatchTerms terms) {}

  void save(Long userId, SigningRequest request) {
    try {
      redis.opsForValue().set(PREFIX + userId, MAPPER.writeValueAsString(request), ttl);
    } catch (DataAccessException e) {
      log.error("price watch signing request not saved: user={}", userId, e);
      throw new GeneralException(AutoPaymentErrorCode.SIGNING_STORE_UNAVAILABLE, e);
    }
  }

  /** 꺼내고 지운다. 없으면(만료 · 이미 씀 · 새 요청으로 덮임) 비어 있다. */
  Optional<SigningRequest> take(Long userId) {
    String value;
    try {
      value = redis.opsForValue().getAndDelete(PREFIX + userId);
    } catch (DataAccessException e) {
      log.error("price watch signing request not read: user={}", userId, e);
      throw new GeneralException(AutoPaymentErrorCode.SIGNING_STORE_UNAVAILABLE, e);
    }
    if (value == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(MAPPER.readValue(value, SigningRequest.class));
    } catch (JacksonException e) {
      log.warn("price watch signing request is not readable: user={}", userId);
      return Optional.empty();
    }
  }

  Duration ttl() {
    return ttl;
  }
}
