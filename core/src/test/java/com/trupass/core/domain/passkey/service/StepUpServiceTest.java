package com.trupass.core.domain.passkey.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.passkey.repository.PasskeyResetRepository;
import com.trupass.core.domain.passkey.service.StepUpTokenStore.Grant;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.code.BaseErrorCode;
import com.trupass.core.global.apiPayload.code.GeneralErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.global.config.TrupassProperties;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.PasskeyTestAuthenticator;
import com.trupass.core.support.PasskeyTestProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;

class StepUpServiceTest {
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final Duration MIN_AGE = Duration.ofHours(72);
  private static final long AUTH_TIME = NOW.minusSeconds(60).getEpochSecond();
  private static final String SESSION_ID = "session-a";
  private static final String TOKEN = "a".repeat(43);

  private final UserService userService = mock(UserService.class);
  private final PasskeyCredentialRepository repository = mock(PasskeyCredentialRepository.class);
  private final PasskeyChallengeStore challengeStore = mock(PasskeyChallengeStore.class);
  private final StepUpTokenStore tokenStore = mock(StepUpTokenStore.class);
  private final RecentLoginGate recentLoginGate = mock(RecentLoginGate.class);

  private final StepUpService service = service(PasskeyTestProperties.passkey());

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void 자기_자신의_삭제는_언제나_승인할_수_있다() {
    PasskeyCredential fresh = passkey(5L, NOW);

    assertThat(StepUpService.canApproveDelete(fresh, fresh, NOW, MIN_AGE)).isTrue();
  }

  @Test
  void 먼저_등록한_패스키는_나중에_등록한_패스키의_삭제를_바로_승인할_수_있다() {
    PasskeyCredential older = passkey(1L, NOW.minusSeconds(10));
    PasskeyCredential newer = passkey(2L, NOW);

    assertThat(StepUpService.canApproveDelete(older, newer, NOW, MIN_AGE)).isTrue();
    // 두 패스키를 방금 연달아 등록했어도 먼저 등록한 쪽은 승인할 수 있다.
    assertThat(StepUpService.canApproveDelete(passkey(1L, NOW), newer, NOW, MIN_AGE)).isTrue();
  }

  @Test
  void 나중에_등록한_패스키는_72시간이_지나야_먼저_등록한_패스키의_삭제를_승인할_수_있다() {
    PasskeyCredential older = passkey(1L, NOW.minus(Duration.ofDays(30)));
    PasskeyCredential newer = passkey(2L, NOW);

    assertThat(StepUpService.canApproveDelete(newer, older, NOW, MIN_AGE)).isFalse();
    assertThat(
            StepUpService.canApproveDelete(
                newer, older, NOW.plus(MIN_AGE).minusSeconds(1), MIN_AGE))
        .isFalse();
    assertThat(StepUpService.canApproveDelete(newer, older, NOW.plus(MIN_AGE), MIN_AGE)).isTrue();
    assertThat(
            StepUpService.canApproveDelete(newer, older, NOW.plus(MIN_AGE).plusSeconds(1), MIN_AGE))
        .isTrue();
  }

  @Test
  void 최소_나이를_0으로_두면_제약이_없다() {
    PasskeyCredential older = passkey(1L, NOW.minus(Duration.ofDays(30)));
    PasskeyCredential newer = passkey(2L, NOW);

    assertThat(StepUpService.canApproveDelete(newer, older, NOW, Duration.ZERO)).isTrue();
  }

  @Test
  void 탈퇴한_회원이면_Redis를_보지_않고_그대로_거절한다() {
    given(userService.getMe(7L)).willThrow(new GeneralException(UserErrorCode.WITHDRAWN_USER));

    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, TOKEN),
        UserErrorCode.WITHDRAWN_USER);
    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, null),
        UserErrorCode.WITHDRAWN_USER);
    assertError(
        () -> service.options(7L, StepUpAction.USER_WITHDRAW, null), UserErrorCode.WITHDRAWN_USER);

    verifyNoInteractions(tokenStore, challengeStore, recentLoginGate, repository);
  }

  @Test
  void 설정이_미완이면_사용자도_Redis도_보지_않고_닫는다() {
    TrupassProperties.Passkey unconfigured =
        new TrupassProperties.Passkey(
            "",
            "Trupass",
            List.of(),
            Duration.ofMinutes(5),
            Duration.ofMinutes(5),
            Duration.ofMinutes(10),
            Duration.ofMinutes(5),
            MIN_AGE,
            10,
            new TrupassProperties.PasskeyReset(Duration.ofHours(72), Duration.ofDays(7), true));
    StepUpService closed = service(unconfigured);

    assertError(
        () -> closed.require(7L, StepUpAction.USER_WITHDRAW, null, TOKEN),
        PasskeyErrorCode.NOT_CONFIGURED);
    assertError(
        () -> closed.options(7L, StepUpAction.USER_WITHDRAW, null),
        PasskeyErrorCode.NOT_CONFIGURED);

    verifyNoInteractions(userService, tokenStore, challengeStore, recentLoginGate, repository);
  }

  @Test
  void 헤더가_없으면_패스키가_있는_사용자는_재확인을_요구받는다() {
    given(repository.existsByUserId(7L)).willReturn(true);

    for (String header : new String[] {null, "", "  "}) {
      assertError(
          () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, header),
          PasskeyErrorCode.STEP_UP_REQUIRED);
    }
    // 패스키가 있으면 최근 로그인으로 대신할 수 없다.
    verifyNoInteractions(recentLoginGate, tokenStore);
  }

  @Test
  void 헤더가_없고_패스키도_없으면_탈퇴만_검증된_최근_로그인으로_통과한다() {
    given(repository.existsByUserId(7L)).willReturn(false);

    assertError(
        () -> service.require(7L, StepUpAction.PAYMENT_METHOD_REGISTER, null, null),
        PasskeyErrorCode.NO_PASSKEY);
    assertError(
        () -> service.require(7L, StepUpAction.PAYMENT_METHOD_DELETE, "3", null),
        PasskeyErrorCode.NO_PASSKEY);
    assertError(
        () -> service.require(7L, StepUpAction.PASSKEY_REGISTER, null, null),
        PasskeyErrorCode.NO_PASSKEY);
    verifyNoInteractions(recentLoginGate);

    given(recentLoginGate.passes(7L)).willReturn(false);
    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, null),
        PasskeyErrorCode.RECENT_LOGIN_REQUIRED_FOR_WITHDRAW);

    given(recentLoginGate.passes(7L)).willReturn(true);
    assertThatCode(() -> service.require(7L, StepUpAction.USER_WITHDRAW, null, null))
        .doesNotThrowAnyException();
    verifyNoInteractions(tokenStore);
  }

  @Test
  void 형식이_틀린_헤더는_Redis를_보지_않고_거절한다() {
    loginSession(SESSION_ID);

    for (String header :
        List.of("short", "a".repeat(44), "a".repeat(42) + "=", "a".repeat(42) + "+")) {
      assertError(
          () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, header),
          PasskeyErrorCode.STEP_UP_INVALID);
    }
    verifyNoInteractions(tokenStore);
  }

  @Test
  void 세션_식별자가_없는_access_token이면_재확인_토큰을_소모하지_않는다() {
    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, TOKEN),
        GeneralErrorCode.INVALID_TOKEN);

    // auth_time만 있고 sid가 없는 토큰(세션 식별자를 넣기 전에 발급한 토큰)
    loginSession(null);
    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, TOKEN),
        GeneralErrorCode.INVALID_TOKEN);

    verify(tokenStore, never()).consume(anyString());
  }

  @Test
  void 토큰이_승인한_내용과_요청이_모두_맞아야_통과한다() {
    loginSession(SESSION_ID);
    given(repository.existsByIdAndUserId(3L, 7L)).willReturn(true);

    given(tokenStore.consume(TOKEN))
        .willReturn(
            Optional.of(new Grant(7L, StepUpAction.PAYMENT_METHOD_DELETE, "12", SESSION_ID, 3L)));
    assertThatCode(() -> service.require(7L, StepUpAction.PAYMENT_METHOD_DELETE, "12", TOKEN))
        .doesNotThrowAnyException();

    // 다른 대상 · 다른 동작 · 다른 사용자 · 다른 세션
    assertError(
        () -> service.require(7L, StepUpAction.PAYMENT_METHOD_DELETE, "13", TOKEN),
        PasskeyErrorCode.STEP_UP_INVALID);
    assertError(
        () -> service.require(7L, StepUpAction.PASSKEY_DELETE, "12", TOKEN),
        PasskeyErrorCode.STEP_UP_INVALID);
    assertError(
        () -> service.require(8L, StepUpAction.PAYMENT_METHOD_DELETE, "12", TOKEN),
        PasskeyErrorCode.STEP_UP_INVALID);
    // 같은 초에 시작한(auth_time이 같은) 다른 세션
    loginSession("session-b");
    assertError(
        () -> service.require(7L, StepUpAction.PAYMENT_METHOD_DELETE, "12", TOKEN),
        PasskeyErrorCode.STEP_UP_INVALID);
  }

  @Test
  void 대상이_없는_동작의_토큰은_대상이_붙은_요청에_쓸_수_없다() {
    loginSession(SESSION_ID);
    given(repository.existsByIdAndUserId(3L, 7L)).willReturn(true);
    given(tokenStore.consume(TOKEN))
        .willReturn(Optional.of(new Grant(7L, StepUpAction.USER_WITHDRAW, null, SESSION_ID, 3L)));

    assertThatCode(() -> service.require(7L, StepUpAction.USER_WITHDRAW, null, TOKEN))
        .doesNotThrowAnyException();
    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, "1", TOKEN),
        PasskeyErrorCode.STEP_UP_INVALID);
  }

  @Test
  void 없는_토큰이거나_재확인에_쓴_패스키가_삭제됐으면_거절한다() {
    loginSession(SESSION_ID);

    given(tokenStore.consume(TOKEN)).willReturn(Optional.empty());
    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, TOKEN),
        PasskeyErrorCode.STEP_UP_INVALID);

    given(tokenStore.consume(TOKEN))
        .willReturn(Optional.of(new Grant(7L, StepUpAction.USER_WITHDRAW, null, SESSION_ID, 3L)));
    given(repository.existsByIdAndUserId(3L, 7L)).willReturn(false);
    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, TOKEN),
        PasskeyErrorCode.STEP_UP_INVALID);
  }

  @Test
  void Redis를_읽지_못하면_통과시키지_않는다() {
    loginSession(SESSION_ID);
    given(tokenStore.consume(TOKEN))
        .willThrow(new GeneralException(PasskeyErrorCode.STORE_UNAVAILABLE));

    assertError(
        () -> service.require(7L, StepUpAction.USER_WITHDRAW, null, TOKEN),
        PasskeyErrorCode.STORE_UNAVAILABLE);
  }

  @Test
  void 대상_규칙에_맞지_않는_재확인_요청은_잘못된_요청이다() {
    assertError(
        () -> service.options(7L, StepUpAction.USER_WITHDRAW, "1"), GeneralErrorCode.BAD_REQUEST);
    assertError(
        () -> service.options(7L, StepUpAction.PAYMENT_METHOD_DELETE, null),
        GeneralErrorCode.BAD_REQUEST);
    verifyNoInteractions(challengeStore);
  }

  private StepUpService service(TrupassProperties.Passkey passkey) {
    return new StepUpService(
        userService,
        repository,
        new PasskeyAssertionService(
            repository,
            mock(PasskeyResetRepository.class),
            mock(WebAuthnVerifier.class),
            new MutableClock(NOW)),
        challengeStore,
        tokenStore,
        recentLoginGate,
        PasskeyRelyingParty.resolve(passkey, List.of(PasskeyTestAuthenticator.ORIGIN)),
        PasskeyTestProperties.properties(passkey),
        new MutableClock(NOW));
  }

  private static PasskeyCredential passkey(Long id, Instant createdAt) {
    PasskeyCredential passkey =
        new PasskeyCredential(
            7L,
            "credential-" + id,
            "aGFuZGxl",
            "AAAA",
            0,
            true,
            false,
            false,
            List.of(),
            null,
            createdAt);
    ReflectionTestUtils.setField(passkey, "id", id);
    return passkey;
  }

  /**
   * 요청의 access token을 SecurityContext에 넣는다. 세션은 {@code sid} 클레임으로 가려진다. 세션 시작 시각({@code
   * auth_time})은 어느 세션이든 같게 둔다. {@code sessionId}가 null이면 {@code sid}가 없는 토큰이다.
   */
  private static void loginSession(@Nullable String sessionId) {
    Jwt.Builder jwt =
        Jwt.withTokenValue("token")
            .header("alg", "HS256")
            .subject("7")
            .claim("auth_time", AUTH_TIME);
    if (sessionId != null) {
      jwt.claim("sid", sessionId);
    }
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build()));
  }

  private static void assertError(ThrowingCallable call, BaseErrorCode expected) {
    assertThatThrownBy(call)
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(expected);
  }
}
