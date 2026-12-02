package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;
import com.trupass.core.domain.passkey.dto.PasskeyResDTO;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.code.GeneralErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.global.config.TrupassProperties;
import com.trupass.core.global.security.LoginSessions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 패스키 재확인(step-up). 민감 동작(탈퇴 · 결제수단 등록 · 삭제 · 패스키 추가 · 삭제) 직전에 패스키로 본인을 다시 확인하고, 그 동작 한 번에만 쓸 수 있는
 * 재확인 토큰을 발급 · 검사한다.
 *
 * <p>흐름: {@link #options}로 challenge를 받고 → 브라우저가 패스키로 서명하고 → {@link #verify}가 서명을 확인해 토큰을 주고 → 민감
 * 동작 controller가 첫 줄에서 {@link #require}로 토큰을 검사 · 소모한다.
 *
 * <p>Redis 호출이 DB 트랜잭션에 들어가지 않게 이 클래스에서는 트랜잭션을 열지 않는다. challenge · 토큰 · credential JSON · 헤더 값은 로그에
 * 남기지 않는다.
 */
@Service
public class StepUpService {
  /** 재확인 토큰을 싣는 요청 헤더. */
  public static final String HEADER = "X-Step-Up-Token";

  private static final Logger log = LoggerFactory.getLogger(StepUpService.class);

  /** 재확인 토큰의 모양(난수 32바이트의 base64url). 이 모양이 아니면 Redis를 보지 않는다. */
  private static final Pattern TOKEN_FORMAT = Pattern.compile("^[A-Za-z0-9_-]{43}$");

  private static final long TIMEOUT_MILLIS = 60_000;

  private final UserService userService;
  private final PasskeyCredentialRepository passkeyCredentialRepository;
  private final WebAuthnVerifier webAuthnVerifier;
  private final PasskeyChallengeStore challengeStore;
  private final StepUpTokenStore tokenStore;
  private final RecentLoginGate recentLoginGate;
  private final PasskeyRelyingParty relyingParty;
  private final Duration deleteApprovalMinAge;
  private final Clock clock;

  public StepUpService(
      UserService userService,
      PasskeyCredentialRepository passkeyCredentialRepository,
      WebAuthnVerifier webAuthnVerifier,
      PasskeyChallengeStore challengeStore,
      StepUpTokenStore tokenStore,
      RecentLoginGate recentLoginGate,
      PasskeyRelyingParty relyingParty,
      TrupassProperties properties,
      Clock clock) {
    this.userService = userService;
    this.passkeyCredentialRepository = passkeyCredentialRepository;
    this.webAuthnVerifier = webAuthnVerifier;
    this.challengeStore = challengeStore;
    this.tokenStore = tokenStore;
    this.recentLoginGate = recentLoginGate;
    this.relyingParty = relyingParty;
    this.deleteApprovalMinAge = properties.passkey().deleteApprovalMinAge();
    this.clock = clock;
  }

  /**
   * 이 패스키로 인증해서 대상 패스키의 삭제를 승인할 수 있는가. 방금 몰래 등록한 패스키로 원래 주인의 패스키를 지우지 못하게 한다.
   *
   * @param minAge 나중에 등록한 패스키가 먼저 등록한 패스키를 지우려면 등록 뒤 이만큼 지나야 한다
   */
  static boolean canApproveDelete(
      PasskeyCredential approver, PasskeyCredential target, Instant now, Duration minAge) {
    if (approver.getId().equals(target.getId())) {
      return true; // 자기 자신은 언제나 지울 수 있다
    }
    if (approver.getId() < target.getId()) {
      return true; // 먼저 등록한 패스키는 나중 것을 지울 수 있다
    }
    return !approver.getCreatedAt().plus(minAge).isAfter(now);
  }

  /** 재확인 시작. challenge를 만들어 저장하고 브라우저에 넘길 옵션을 돌려준다. */
  public StepUpResDTO.Options options(Long userId, StepUpAction action, @Nullable String targetId) {
    requireConfigured();
    if (action.hasTarget() != (targetId != null)) {
      throw new GeneralException(GeneralErrorCode.BAD_REQUEST);
    }
    userService.getMe(userId);
    List<PasskeyCredential> passkeys =
        passkeyCredentialRepository.findAllByUserIdOrderByIdAsc(userId);
    if (passkeys.isEmpty()) {
      throw new GeneralException(PasskeyErrorCode.NO_PASSKEY);
    }
    List<PasskeyCredential> allowed = passkeys;
    if (action == StepUpAction.PASSKEY_DELETE) {
      PasskeyCredential target =
          passkeys.stream()
              .filter(passkey -> String.valueOf(passkey.getId()).equals(targetId))
              .findFirst()
              .orElseThrow(() -> new GeneralException(PasskeyErrorCode.PASSKEY_NOT_FOUND));
      Instant now = clock.instant();
      allowed =
          passkeys.stream()
              .filter(passkey -> canApproveDelete(passkey, target, now, deleteApprovalMinAge))
              .toList();
    }
    String sessionId = LoginSessions.id();
    String challenge = Base64Url.random32();
    challengeStore.saveStepUp(
        userId, new PasskeyChallengeStore.StepUp(challenge, action, targetId, sessionId));
    return new StepUpResDTO.Options(
        new StepUpResDTO.RequestOptions(
            challenge,
            TIMEOUT_MILLIS,
            relyingParty.rpId(),
            allowed.stream().map(PasskeyResDTO.CredentialDescriptor::of).toList(),
            "required"),
        challengeStore.ttl().toSeconds());
  }

  /** 재확인 완료. 패스키 서명을 확인하고 재확인 토큰을 발급한다. challenge는 성공하든 실패하든 한 번만 쓴다. */
  public StepUpResDTO.Token verify(Long userId, JsonNode credential) {
    requireConfigured();
    // 형식이 틀린 요청은 challenge를 소모하지 않는다.
    String json = CredentialJson.assertion(credential);
    String sessionId = LoginSessions.id();
    PasskeyChallengeStore.StepUp challenge =
        challengeStore
            .takeStepUp(userId)
            .filter(stored -> stored.sessionId().equals(sessionId))
            .orElseThrow(() -> new GeneralException(PasskeyErrorCode.CHALLENGE_NOT_FOUND));

    // 없는 credential과 남의 credential을 구분해 알리지 않는다.
    String credentialId = webAuthnVerifier.credentialIdOf(json);
    PasskeyCredential passkey =
        passkeyCredentialRepository
            .findByCredentialId(credentialId)
            .filter(found -> found.getUserId().equals(userId))
            .orElseThrow(() -> {
              log.warn("패스키 재확인 실패: 이 사용자의 패스키가 아닌 credential 이다. userId={}", userId);
              return new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
            });

    WebAuthnClientDTO.AssertionResult result;
    try {
      result =
          webAuthnVerifier.verifyAssertion(
              json,
              PasskeyChallengeStore.challengeBytes(challenge.challenge()),
              new WebAuthnClientDTO.StoredCredential(
                  passkey.getAttestedCredentialData(),
                  passkey.getSignCount(),
                  passkey.isUvInitialized(),
                  passkey.isBackupEligible(),
                  passkey.isBackedUp(),
                  passkey.getTransports()));
    } catch (GeneralException e) {
      log.warn("패스키 재확인 실패. userId={}, passkeyId={}", userId, passkey.getId());
      throw e;
    }
    if (result.userHandle() != null && !result.userHandle().equals(passkey.getUserHandle())) {
      log.warn(
          "패스키 재확인 실패: user handle 이 저장된 값과 다르다. userId={}, passkeyId={}", userId, passkey.getId());
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }

    // 서명은 유효했다. 아래에서 거절되더라도 사용 기록은 남긴다.
    Instant now = clock.instant();
    passkeyCredentialRepository.recordUse(
        passkey.getId(), result.signCount(), result.backedUp(), now);

    if (challenge.action() == StepUpAction.PASSKEY_DELETE) {
      PasskeyCredential target = findDeleteTarget(userId, challenge.targetId());
      if (!canApproveDelete(passkey, target, now, deleteApprovalMinAge)) {
        log.warn(
            "최근에 등록한 패스키로 먼저 등록한 패스키의 삭제를 승인하려 했다. 거절한다. userId={}, passkeyId={}, targetPasskeyId={}",
            userId,
            passkey.getId(),
            target.getId());
        throw new GeneralException(PasskeyErrorCode.APPROVER_TOO_NEW);
      }
    }

    String token =
        tokenStore.issue(
            new StepUpTokenStore.Grant(
                userId, challenge.action(), challenge.targetId(), sessionId, passkey.getId()));
    return new StepUpResDTO.Token(token, tokenStore.ttl().toSeconds());
  }

  /**
   * 민감 동작 controller 메서드의 첫 줄에서 부른다. 이 요청이 재확인을 마쳤는지 보고, 토큰을 소모한다. 통과하지 못하면 예외를 던진다.
   *
   * <p>토큰은 사용자 · 동작 · 대상 · 로그인 세션 · 인증에 쓴 패스키에 묶여 있다. 꺼낸 뒤 하나라도 다르면 거절하고, 그때 토큰은 이미 소모됐다. 이 뒤의 업무
   * 처리가 실패해도 토큰은 돌아오지 않는다.
   *
   * <p>패스키가 하나도 없는 사용자는 재확인을 할 수 없다. 탈퇴만은 첫 패스키 등록과 같은 관문({@link RecentLoginGate})으로 받아 준다(탈퇴가 가입보다
   * 어려워지면 안 된다). 그 밖의 동작은 패스키를 먼저 등록해야 한다.
   *
   * @param targetId 동작 대상의 id(경로 id의 십진 표기). 대상이 없는 동작이면 null
   * @param headerValue {@code X-Step-Up-Token} 헤더 값. 없으면 null
   */
  public void require(
      Long userId, StepUpAction action, @Nullable String targetId, @Nullable String headerValue) {
    requireConfigured();
    // access token 폐기 기록은 Redis 장애 때 통과시키므로, 탈퇴한 회원의 토큰이 여기까지 올 수 있다. DB로 한 번 더 본다.
    userService.getMe(userId);

    if (headerValue == null || headerValue.isBlank()) {
      if (passkeyCredentialRepository.existsByUserId(userId)) {
        throw new GeneralException(PasskeyErrorCode.STEP_UP_REQUIRED);
      }
      if (action != StepUpAction.USER_WITHDRAW) {
        throw new GeneralException(PasskeyErrorCode.NO_PASSKEY);
      }
      if (!recentLoginGate.passes(userId)) {
        throw new GeneralException(PasskeyErrorCode.RECENT_LOGIN_REQUIRED_FOR_WITHDRAW);
      }
      log.info("패스키 없는 탈퇴 승인 userId={}", userId);
      return;
    }
    if (!TOKEN_FORMAT.matcher(headerValue).matches()) {
      throw new GeneralException(PasskeyErrorCode.STEP_UP_INVALID);
    }
    // sid 가 없는 access token(COMMON401_1)은 재확인 토큰을 소모하기 전에 거절한다.
    String sessionId = LoginSessions.id();
    StepUpTokenStore.Grant grant =
        tokenStore
            .consume(headerValue)
            .orElseThrow(() -> new GeneralException(PasskeyErrorCode.STEP_UP_INVALID));
    boolean matches =
        grant.userId().equals(userId)
            && grant.action() == action
            && Objects.equals(grant.targetId(), targetId)
            && grant.sessionId().equals(sessionId);
    if (!matches) {
      log.warn("재확인 토큰이 이 요청과 맞지 않는다(사용자 · 동작 · 대상 · 세션). userId={}, action={}", userId, action);
      throw new GeneralException(PasskeyErrorCode.STEP_UP_INVALID);
    }
    if (!passkeyCredentialRepository.existsByIdAndUserId(grant.passkeyId(), userId)) {
      log.warn(
          "재확인에 쓴 패스키가 그 사이 삭제됐다. userId={}, passkeyId={}, action={}",
          userId,
          grant.passkeyId(),
          action);
      throw new GeneralException(PasskeyErrorCode.STEP_UP_INVALID);
    }
  }

  private void requireConfigured() {
    if (!relyingParty.isConfigured()) {
      throw new GeneralException(PasskeyErrorCode.NOT_CONFIGURED);
    }
  }

  private PasskeyCredential findDeleteTarget(Long userId, @Nullable String targetId) {
    long id;
    try {
      id = Long.parseLong(Objects.requireNonNullElse(targetId, ""));
    } catch (NumberFormatException e) {
      throw new GeneralException(PasskeyErrorCode.PASSKEY_NOT_FOUND);
    }
    return passkeyCredentialRepository
        .findByIdAndUserId(id, userId)
        .orElseThrow(() -> new GeneralException(PasskeyErrorCode.PASSKEY_NOT_FOUND));
  }
}
