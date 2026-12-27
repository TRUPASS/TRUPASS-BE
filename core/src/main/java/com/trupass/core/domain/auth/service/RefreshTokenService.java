package com.trupass.core.domain.auth.service;

import com.trupass.core.domain.auth.entity.RefreshToken;
import com.trupass.core.domain.auth.event.AccessTokenRevokedEvent;
import com.trupass.core.domain.auth.exception.AuthErrorCode;
import com.trupass.core.domain.auth.repository.RefreshTokenRepository;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import com.trupass.core.global.security.LoginSessions;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * refresh token 발급·교체·폐기. 원문은 사용자에게만 주고 DB에는 해시만 저장한다.
 *
 * <p>로그아웃 · 재사용 감지 · 탈퇴로 refresh token을 폐기할 때는 {@link AccessTokenRevokedEvent}도 발행해, 이미 발급한 access
 * token까지 막는다.
 *
 * <p>세션 수명은 두 한도로 제한한다(#55). 미사용 만료({@code refresh-token-ttl})는 마지막 발급 뒤 재발급 없이 지난 시간이고, 절대
 * 만료({@code session-max-age})는 로그인한 뒤 지난 시간이다. 교체한 토큰은 세션 시작 시각을 이어받으므로 재발급을 계속해도 세션 끝은 미뤄지지 않는다.
 *
 * <p>교체한 토큰은 세션 식별자도 이어받는다. 패스키 · 본인 재확인이 "같은 세션인가"를 이 값으로 가린다(#56).
 */
@Service
public class RefreshTokenService {
  private static final SecureRandom RANDOM = new SecureRandom();

  private final RefreshTokenRepository refreshTokenRepository;
  private final UserService userService;
  private final TrupassProperties properties;
  private final Clock clock;
  private final ApplicationEventPublisher events;

  public RefreshTokenService(
      RefreshTokenRepository refreshTokenRepository,
      UserService userService,
      TrupassProperties properties,
      Clock clock,
      ApplicationEventPublisher events) {
    this.refreshTokenRepository = refreshTokenRepository;
    this.userService = userService;
    this.properties = properties;
    this.clock = clock;
    this.events = events;
  }

  /**
   * 회원이 탈퇴하면 그 회원의 refresh token을 모두 폐기하고 access token도 막는다. 탈퇴와 같은 트랜잭션에서 동기로 돌아, 탈퇴가 되돌려지면 폐기도 함께
   * 되돌려진다. access token 폐기 기록은 탈퇴가 커밋된 뒤에 남는다.
   */
  @EventListener
  @Transactional
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    Instant now = clock.instant();
    refreshTokenRepository.revokeAllByUserId(event.userId(), now);
    events.publishEvent(new AccessTokenRevokedEvent(event.userId(), now));
  }

  /**
   * 새 refresh token을 만들어 저장하고 원문을 돌려준다.
   *
   * <p>만료 시각은 {@code now + refresh-token-ttl}과 세션 끝({@code sessionStartedAt + session-max-age}) 중
   * 이른 쪽이다.
   *
   * @param now 이 토큰 쌍의 발급 시각. access token · 응답의 남은 시간과 같은 시각을 쓰도록 부르는 쪽이 넘긴다.
   * @param sessionStartedAt 로그인이면 {@code now}, 재발급이면 {@link #consume}이 돌려준 이전 토큰의 세션 시작 시각.
   * @param sessionId 로그인이면 새로 만든 세션 식별자, 재발급이면 {@link #consume}이 돌려준 이전 토큰의 세션 식별자.
   */
  @Transactional
  public String issue(Long userId, Instant now, Instant sessionStartedAt, String sessionId) {
    String raw = newRawToken();
    refreshTokenRepository.save(
        new RefreshToken(
            userId,
            hash(raw),
            properties.auth().jwt().refreshTokenExpiresAt(now, sessionStartedAt),
            now,
            sessionStartedAt,
            sessionId));
    return raw;
  }

  /**
   * refresh token을 한 번 쓰고 폐기한다. 돌려준 userId · 세션 시작 시각 · 세션 식별자 · 기준 시각으로 새 토큰 쌍을 발급한다.
   *
   * <p>이미 폐기된 토큰이 다시 오면 탈취로 보고 그 사용자의 refresh token을 모두 폐기하고 access token도 막는다. 예외를 던지지만 {@code
   * noRollbackFor}라서 폐기는 커밋되고, access token 폐기 기록은 그 커밋 뒤에 남는다.
   *
   * <p>같은 토큰이 동시에 와도 행 락({@link #lock})으로 한 줄로 세운다(#17). 뒤에 온 요청은 앞 요청이 커밋할 때까지 기다렸다가 "폐기됨"을 읽고 위의
   * 재사용 분기로 간다. 이 분기가 앞 요청이 방금 발급한 새 refresh token까지 폐기하려면 발급이 같은 트랜잭션 안에 있어야 하므로 {@link
   * AuthService#refresh}가 트랜잭션을 열고 이 메서드는 거기에 참여한다.
   *
   * <p>{@code now}는 락을 잡은 뒤에 읽는다. 뒤에 온 요청의 기준 시각이 앞 요청이 커밋 전에 만든 access token의 발급 시각보다 앞서지 않게 하기
   * 위해서다.
   *
   * <p>폐기되지 않은 토큰은 수명을 본다(#55). 세션 절대 만료가 지났거나 {@link
   * TrupassProperties.Jwt#MIN_ROTATION_REMAINING}보다 적게 남았으면, 또는 미사용 만료가 지났으면 {@code AUTH401_4}다.
   * 한도는 저장된 {@code expires_at}만 믿지 않고 지금 설정으로 다시 계산하므로, 한도를 줄이기 전에 발급된 토큰(14일짜리)도 새 한도를 따른다.
   *
   * <p>만료로 거절할 때는 토큰을 폐기하지 않는다. 폐기하면 클라이언트가 같은 토큰으로 다시 시도했을 때 위의 재사용 분기로 들어가 그 사용자의 모든 기기가 로그아웃된다.
   * 이 경로는 DB를 바꾸지 않으므로 트랜잭션이 커밋되든 롤백되든 결과가 같다.
   */
  @Transactional(noRollbackFor = GeneralException.class)
  public Consumed consume(String rawToken) {
    RefreshToken token =
        lock(rawToken).orElseThrow(() -> new GeneralException(AuthErrorCode.INVALID_REFRESH_TOKEN));
    Instant now = clock.instant();
    if (token.isRevoked()) {
      refreshTokenRepository.revokeAllByUserId(token.getUserId(), now);
      events.publishEvent(new AccessTokenRevokedEvent(token.getUserId(), now));
      throw new GeneralException(AuthErrorCode.INVALID_REFRESH_TOKEN);
    }
    if (isSessionExpired(token, now) || isIdleExpired(token, now)) {
      throw new GeneralException(AuthErrorCode.SESSION_EXPIRED);
    }
    token.revoke(now);
    return new Consumed(token.getUserId(), token.getSessionStartedAt(), sessionIdOf(token), now);
  }

  /**
   * 토큰 주인의 회원 행과 토큰 행을 차례로 잠그고 읽는다. 없는 토큰이면 비어 있다.
   *
   * <p>토큰 행만 잠그면 같은 회원의 다른 토큰으로 하는 재발급과 겹친다. 이미 쓴 토큰이 다시 와서 그 회원의 토큰을 모두 폐기하는 동안, 더 새 토큰으로 하던 재발급이
   * 폐기가 보지 못한 새 토큰을 커밋하면 그 토큰이 살아남는다. 훔친 토큰으로 재발급을 되풀이하는 쪽은 그렇게 재사용 감지를 피할 수 있다. 탈퇴({@link
   * UserService#withdraw})도 회원 행을 먼저 잠그므로 순서가 같아 교착이 없다.
   */
  private Optional<RefreshToken> lock(String rawToken) {
    String tokenHash = hash(rawToken);
    return refreshTokenRepository
        .findUserIdByTokenHash(tokenHash)
        .flatMap(userId -> {
          userService.lockUser(userId);
          return refreshTokenRepository.findByTokenHashForUpdate(tokenHash);
        });
  }

  /**
   * 새 토큰이 이어받을 세션 식별자. 식별자가 없는 옛 행이면 여기서 새로 만들어 주고, 그 뒤 재발급부터는 그 값을 이어받는다.
   *
   * <p>새로 만든 값은 "검증된 최근 로그인" 표식과 같을 수 없으므로, 옛 세션이 이 재발급으로 검증된 세션이 되지는 않는다.
   */
  private static String sessionIdOf(RefreshToken token) {
    String sessionId = token.getSessionId();
    return sessionId != null ? sessionId : LoginSessions.newId();
  }

  /** 세션 절대 만료. 끝났거나, 새 토큰 쌍을 줘도 쓸 시간이 회전 하한보다 적게 남은 경우다. */
  private boolean isSessionExpired(RefreshToken token, Instant now) {
    var jwt = properties.auth().jwt();
    Duration remaining = Duration.between(now, jwt.sessionExpiresAt(token.getSessionStartedAt()));
    return remaining.compareTo(TrupassProperties.Jwt.MIN_ROTATION_REMAINING) < 0;
  }

  /**
   * 미사용 만료. 저장된 {@code expires_at}과 지금 설정으로 계산한 {@code 발급 시각 + refresh-token-ttl} 중 이른 쪽을 넘겼는지 본다.
   */
  private boolean isIdleExpired(RefreshToken token, Instant now) {
    Instant byCurrentTtl = token.getCreatedAt().plus(properties.auth().jwt().refreshTokenTtl());
    Instant idleExpiresAt =
        token.getExpiresAt().isBefore(byCurrentTtl) ? token.getExpiresAt() : byCurrentTtl;
    return !now.isBefore(idleExpiresAt);
  }

  /**
   * {@link #consume} 결과.
   *
   * @param sessionStartedAt 새 토큰이 이어받을 세션 시작 시각.
   * @param sessionId 새 토큰이 이어받을 세션 식별자.
   * @param consumedAt 락을 잡은 뒤 읽은 기준 시각. 새 토큰 쌍의 발급 시각으로 쓴다.
   */
  public record Consumed(
      Long userId, Instant sessionStartedAt, String sessionId, Instant consumedAt) {}

  /**
   * 로그아웃. 이 refresh token이 속한 세션의 refresh token을 모두 폐기하고, 이 사용자의 access token을 모두 막는다(다른 기기도 401을
   * 받고 자기 refresh token으로 재발급한다). 없는 토큰이어도 성공으로 본다.
   *
   * <p>재발급({@link #consume})과 같은 행들을 잠근다({@link #lock}). 재발급과 로그아웃이 동시에 오면:
   *
   * <ul>
   *   <li>재발급이 먼저 잠그면 로그아웃은 재발급이 새 토큰 쌍을 커밋할 때까지 기다린다. 그 뒤 세션 단위로 폐기하므로 재발급이 받은 새 refresh token도 함께
   *       폐기되고, 기준 시각을 잠금 뒤에 읽어 재발급이 받은 access token(발급 시각이 이보다 앞선다)도 막힌다.
   *   <li>로그아웃이 먼저 잠그면 재발급은 폐기된 토큰을 읽고 재사용 분기로 간다({@code AUTH401_3}).
   * </ul>
   *
   * <p>세션 식별자가 없는 옛 행이 이미 회전된 상태면(재발급이 새 식별자를 붙여 이어 줄 수 없다) 그 사용자의 refresh token을 모두 폐기한다.
   */
  @Transactional
  public void revoke(String rawToken) {
    lock(rawToken)
        .ifPresent(token -> {
          Instant now = clock.instant();
          boolean alreadyRevoked = token.isRevoked();
          if (!alreadyRevoked) {
            token.revoke(now);
          }
          if (token.getSessionId() != null) {
            refreshTokenRepository.revokeAllBySession(token.getUserId(), token.getSessionId(), now);
          } else if (alreadyRevoked) {
            refreshTokenRepository.revokeAllByUserId(token.getUserId(), now);
          }
          events.publishEvent(new AccessTokenRevokedEvent(token.getUserId(), now));
        });
  }

  private static String newRawToken() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static String hash(String rawToken) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
