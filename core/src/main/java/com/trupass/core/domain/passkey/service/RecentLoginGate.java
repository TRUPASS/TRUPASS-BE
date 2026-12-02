package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import com.trupass.core.global.security.LoginSessions;
import com.trupass.core.global.security.VerifiedLoginStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * "검증된 최근 로그인" 관문. 패스키가 하나도 없는 사용자는 패스키로 재확인할 수 없으므로, 방금 Google 로그인을 한 세션인지로 대신 가린다.
 *
 * <p>첫 패스키 등록({@link PasskeyService})과 패스키가 없는 사용자의 탈퇴({@link StepUpService})가 같이 쓴다. 판정은 여기 한 곳에만
 * 둔다.
 */
@Component
public class RecentLoginGate {
  private static final Logger log = LoggerFactory.getLogger(RecentLoginGate.class);

  private final VerifiedLoginStore verifiedLoginStore;
  private final Duration window;
  private final Clock clock;

  public RecentLoginGate(
      VerifiedLoginStore verifiedLoginStore, TrupassProperties properties, Clock clock) {
    this.verifiedLoginStore = verifiedLoginStore;
    this.window = properties.passkey().recentLoginWindow();
    this.clock = clock;
  }

  /**
   * 지금 요청의 세션이 이 사용자의 가장 최근 검증된 로그인이고, 시작한 지 {@code recent-login-window}(10분) 이내이면 true.
   *
   * <p>"이 세션인가"는 세션 식별자({@code sid})로 가리고, 10분은 세션 시작 시각({@code auth_time})으로 잰다. 시각만 비교하면 이미 쓴 ID
   * 토큰을 같은 초에 다시 보내 만든 세션이 검증된 세션과 구분되지 않는다.
   *
   * <p>세션이 오래됐으면 Redis를 보지 않고 false다. 표식을 읽다가 Redis가 실패하면 통과시키지 않고 {@code PASSKEY503_1}로 닫는다.
   *
   * @throws GeneralException access token에 {@code sid}나 {@code auth_time}이 없으면 {@code COMMON401_1},
   *     Redis를 읽지 못하면 {@code PASSKEY503_1}
   */
  public boolean passes(Long userId) {
    String sessionId = LoginSessions.id();
    Instant startedAt = LoginSessions.startedAt();
    if (Duration.between(startedAt, clock.instant()).compareTo(window) > 0) {
      return false;
    }
    Optional<String> verified;
    try {
      verified = verifiedLoginStore.verifiedSessionId(userId);
    } catch (DataAccessException e) {
      log.error("검증된 최근 로그인 표식을 Redis에서 읽지 못했다. 요청을 거절한다. userId={}", userId, e);
      throw new GeneralException(PasskeyErrorCode.STORE_UNAVAILABLE, e);
    }
    return verified.isPresent() && verified.get().equals(sessionId);
  }
}
