package com.trupass.core.domain.auth.service;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.auth.dto.AuthReqDTO;
import com.trupass.core.domain.auth.dto.AuthResDTO;
import com.trupass.core.domain.auth.exception.AuthErrorCode;
import com.trupass.core.domain.user.dto.UserReqDTO;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import com.trupass.core.global.security.JwtTokenProvider;
import com.trupass.core.global.security.LoginSessions;
import com.trupass.core.global.security.VerifiedLoginStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Google 로그인 → Trupass 토큰 발급.
 *
 * <p>로그인은 규칙 6(트랜잭션 안에서 외부 API 금지)에 따라 트랜잭션을 열지 않는다. Google 검증(외부 호출)을 먼저 끝내고, 사용자 저장과 refresh
 * token 저장은 각 service의 트랜잭션에서 한다.
 *
 * <p>재발급은 외부 호출이 없어서 한 트랜잭션으로 묶는다(#17). 이유는 {@link #refresh} 참고.
 */
@Service
public class AuthService {
  private static final String TOKEN_TYPE = "Bearer";
  private static final long FUTURE_ISSUED_AT_TOLERANCE_SECONDS = 60;

  private final GoogleAuthClient googleAuthClient;
  private final UserService userService;
  private final RefreshTokenService refreshTokenService;
  private final JwtTokenProvider jwtTokenProvider;
  private final TrupassProperties properties;
  private final Clock clock;
  private final VerifiedLoginStore verifiedLoginStore;

  public AuthService(
      GoogleAuthClient googleAuthClient,
      UserService userService,
      RefreshTokenService refreshTokenService,
      JwtTokenProvider jwtTokenProvider,
      TrupassProperties properties,
      Clock clock,
      VerifiedLoginStore verifiedLoginStore) {
    this.googleAuthClient = googleAuthClient;
    this.userService = userService;
    this.refreshTokenService = refreshTokenService;
    this.jwtTokenProvider = jwtTokenProvider;
    this.properties = properties;
    this.clock = clock;
    this.verifiedLoginStore = verifiedLoginStore;
  }

  public AuthResDTO.Login loginWithGoogle(AuthReqDTO.GoogleLogin request) {
    GoogleAuthClientResDTO.IdToken idToken = googleAuthClient.verifyIdToken(request.idToken());
    if (!idToken.emailVerified()) {
      throw new GeneralException(AuthErrorCode.GOOGLE_EMAIL_NOT_VERIFIED);
    }
    UserResDTO.GoogleLogin login =
        userService.loginWithGoogle(
            new UserReqDTO.GoogleProfile(
                idToken.sub(), idToken.email(), idToken.name(), idToken.picture()));
    // 로그인한 지금이 세션 시작이다. 재발급은 이 시각과 세션 식별자를 이어받는다.
    Instant now = clock.instant();
    Long userId = login.user().userId();
    // 세션은 시각이 아니라 로그인마다 새로 만드는 무작위 식별자로 가린다. 시각(초 단위)만 보면 같은 초에 한 다른 로그인과 구분되지 않는다.
    String sessionId = LoginSessions.newId();
    // 방금 발급된 ID 토큰을 처음 제출한 로그인만 "검증된 최근 로그인"으로 적는다. 아니어도 로그인은 그대로 성공한다.
    if (isFresh(idToken, now) && verifiedLoginStore.claimToken(idToken.tokenId())) {
      verifiedLoginStore.markVerified(userId, sessionId);
    }
    return new AuthResDTO.Login(
        issueTokens(userId, now, now, sessionId), login.user(), login.newUser());
  }

  /**
   * ID 토큰이 방금 발급된 것인가. 가로챈 ID 토큰은 만료(약 1시간) 전까지 다시 보낼 수 있어서, 세션 시작 시각만으로는 "방금 Google 인증을 했다"가 되지
   * 않는다. 서버 시계가 조금 느린 경우를 봐서 발급 시각이 60초까지 앞서는 것은 받는다.
   */
  private boolean isFresh(GoogleAuthClientResDTO.IdToken idToken, Instant now) {
    Instant issuedAt = idToken.issuedAt();
    if (issuedAt == null || idToken.tokenId() == null) {
      return false;
    }
    Duration maxAge = properties.passkey().loginTokenMaxAge();
    return !issuedAt.isBefore(now.minus(maxAge))
        && !issuedAt.isAfter(now.plusSeconds(FUTURE_ISSUED_AT_TOLERANCE_SECONDS));
  }

  /**
   * refresh token을 소비하고 새 토큰 쌍을 발급한다. 소비 · refresh token 발급 · access token 생성을 한 트랜잭션에서 한다.
   *
   * <p>같은 토큰이 동시에 오면 뒤에 온 요청은 {@link RefreshTokenService#consume}의 행 락에서 이 트랜잭션이 커밋될 때까지 기다린 뒤
   * 재사용으로 처리된다. 새 refresh token이 따로 커밋되면 그 재사용 처리(사용자 refresh token 일괄 폐기)를 피해 살아남을 수 있어서 소비와 같은
   * 커밋에 넣는다. access token도 커밋 전에 만들어 두어야 뒤에 온 요청이 남기는 기준 시각에 걸린다.
   *
   * <p>재사용으로 판단하면 {@code consume}이 예외를 던지면서도 폐기는 커밋돼야 하므로 여기도 {@code noRollbackFor}를 둔다.
   *
   * <p>새 토큰 쌍은 이전 토큰의 세션 시작 시각을 이어받는다. 재발급을 계속해도 세션 끝({@code session-max-age})은 미뤄지지 않는다(#55). 세션
   * 식별자도 이어받아서, 재발급한 토큰도 같은 세션으로 가려진다.
   */
  @Transactional(noRollbackFor = GeneralException.class)
  public AuthResDTO.Tokens refresh(AuthReqDTO.Refresh request) {
    RefreshTokenService.Consumed consumed = refreshTokenService.consume(request.refreshToken());
    return issueTokens(
        consumed.userId(),
        consumed.consumedAt(),
        consumed.sessionStartedAt(),
        consumed.sessionId());
  }

  public void logout(AuthReqDTO.Logout request) {
    refreshTokenService.revoke(request.refreshToken());
  }

  /** access token · refresh token · 응답의 남은 시간을 모두 같은 {@code now}로 계산한다. */
  private AuthResDTO.Tokens issueTokens(
      Long userId, Instant now, Instant sessionStartedAt, String sessionId) {
    var jwt = properties.auth().jwt();
    return new AuthResDTO.Tokens(
        TOKEN_TYPE,
        jwtTokenProvider.createAccessToken(userId, now, sessionStartedAt, sessionId),
        secondsUntil(now, jwt.accessTokenExpiresAt(now, sessionStartedAt)),
        refreshTokenService.issue(userId, now, sessionStartedAt, sessionId),
        secondsUntil(now, jwt.refreshTokenExpiresAt(now, sessionStartedAt)),
        secondsUntil(now, jwt.sessionExpiresAt(sessionStartedAt)));
  }

  /** 남은 시간(초, 내림). FE가 0을 "이미 만료"로 읽지 않도록 최소 1을 준다. */
  private static long secondsUntil(Instant now, Instant at) {
    return Math.max(1, Duration.between(now, at).toSeconds());
  }
}
