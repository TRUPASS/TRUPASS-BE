package com.trupass.core.domain.mandate.service;

import com.trupass.core.domain.mandate.entity.enums.TermType;
import com.trupass.core.domain.mandate.exception.MandateErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결제 권한 서명 요청을 Redis에 잠깐 둔다. 서명 준비({@code POST /mandates/signing-options})에서 넣고, 등록({@code POST
 * /mandates})에서 한 번 꺼내 쓴다.
 *
 * <p>사용자마다 하나만 둔다({@code mandate:signing:{userId}}). 새로 요청하면 이전 요청을 덮어써서 키가 쌓이지 않는다. 수명은 패스키
 * challenge와 같다({@code trupass.passkey.challenge-ttl}). 꺼낼 때 지워서 같은 서명 요청을 두 번 쓸 수 없다.
 *
 * <p>Redis가 실패하면 {@code MANDATE503_1}로 거절한다. 서명 요청을 확인하지 못한 채 등록을 통과시킬 수 없다. 원문은 로그에 남기지 않는다.
 */
@Component
public class MandateSigningRequestStore {
  private static final Logger log = LoggerFactory.getLogger(MandateSigningRequestStore.class);
  private static final String PREFIX = "mandate:signing:";
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final StringRedisTemplate redis;
  private final Duration ttl;

  public MandateSigningRequestStore(StringRedisTemplate redis, TrupassProperties properties) {
    this.redis = redis;
    this.ttl = properties.passkey().challengeTtl();
  }

  /**
   * 서명 요청 하나.
   *
   * @param sessionId 서명 준비를 한 로그인 세션({@code sid}). 등록은 같은 세션에서만 받는다
   * @param signedPayload 서명 원문. challenge는 이 원문의 SHA-256이다
   * @param document 등록할 때 저장할 권한 내용
   * @param termType 사용자가 고른 유효기간 종류. 서명 원문에는 없고(유효기간 날짜만 서명한다) 등록한 권한을 보여줄 때 쓴다
   */
  public record SigningRequest(
      String signingRequestId,
      String sessionId,
      Long paymentMethodId,
      Instant issuedAt,
      String signedPayload,
      MandateDocument document,
      TermType termType) {}

  public void save(Long userId, SigningRequest request) {
    try {
      redis.opsForValue().set(key(userId), MAPPER.writeValueAsString(request), ttl);
    } catch (DataAccessException e) {
      log.error("결제 권한 서명 요청을 Redis에 쓰지 못했다. 요청을 거절한다. userId={}", userId, e);
      throw new GeneralException(MandateErrorCode.SIGNING_STORE_UNAVAILABLE, e);
    }
  }

  /**
   * 서명 요청을 꺼내고 지운다. 없으면(만료 · 이미 씀 · 새 요청으로 덮임) 비어 있다.
   *
   * <p>{@code termType}이 없는 기록(이 필드를 넣기 전 배포에서 저장한 요청)도 없는 것으로 본다. 그대로 등록하면 감사 기록만 남기고 DB 저장({@code
   * mandates.term_type NOT NULL})에서 실패한다. 이런 기록은 배포 직후 수명(기본 5분) 안에만 있다.
   */
  public Optional<SigningRequest> take(Long userId) {
    String value;
    try {
      value = redis.opsForValue().getAndDelete(key(userId));
    } catch (DataAccessException e) {
      log.error("결제 권한 서명 요청을 Redis에서 읽지 못했다. 요청을 거절한다. userId={}", userId, e);
      throw new GeneralException(MandateErrorCode.SIGNING_STORE_UNAVAILABLE, e);
    }
    if (value == null) {
      return Optional.empty();
    }
    SigningRequest request;
    try {
      request = MAPPER.readValue(value, SigningRequest.class);
    } catch (JacksonException e) {
      log.warn("결제 권한 서명 요청 기록을 해석하지 못했다. 없는 것으로 본다. userId={}", userId);
      return Optional.empty();
    }
    if (request != null && request.termType() == null) {
      log.warn("유효기간 종류가 없는 이전 형식의 결제 권한 서명 요청이다. 없는 것으로 본다. userId={}", userId);
      return Optional.empty();
    }
    return Optional.ofNullable(request);
  }

  public Duration ttl() {
    return ttl;
  }

  static String key(Long userId) {
    return PREFIX + userId;
  }
}
