package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.document.service.AccountMailService;
import com.trupass.core.domain.passkey.client.WebAuthnVerifier;
import com.trupass.core.domain.passkey.client.dto.WebAuthnClientDTO;
import com.trupass.core.domain.passkey.dto.PasskeyResDTO;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import com.trupass.core.domain.passkey.entity.PasskeyCredential;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.global.config.TrupassProperties;
import com.trupass.core.global.security.LoginSessions;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.JsonNode;

/**
 * 패스키 목록 · 등록 · 삭제.
 *
 * <p>등록에는 관문이 있다. 패스키가 하나도 없으면 "검증된 최근 로그인"({@link RecentLoginGate})을, 이미 있으면 기존 패스키로 한 재확인({@link
 * StepUpService#require})을 통과해야 challenge를 받는다. 삭제의 재확인은 controller가 첫 줄에서 한다.
 *
 * <p>Redis 호출이 DB 트랜잭션에 들어가지 않게 이 클래스의 요청 처리 메서드는 트랜잭션을 열지 않는다(쓰기는 repository가 한 문장짜리 트랜잭션으로 한다).
 * challenge와 credential JSON은 로그에 남기지 않는다.
 */
@Service
public class PasskeyService {
  private static final Logger log = LoggerFactory.getLogger(PasskeyService.class);
  private static final String PUBLIC_KEY = "public-key";
  private static final int ALG_ES256 = -7;
  private static final int ALG_RS256 = -257;
  private static final long TIMEOUT_MILLIS = 60_000;

  /** DB 컬럼 길이. 넘으면 저장하다 실패하므로 미리 거절한다. */
  private static final int CREDENTIAL_ID_MAX = 1400;

  private static final int ATTESTED_CREDENTIAL_DATA_MAX = 4000;

  private final PasskeyCredentialRepository passkeyCredentialRepository;
  private final UserService userService;
  private final StepUpService stepUpService;
  private final WebAuthnVerifier webAuthnVerifier;
  private final PasskeyChallengeStore challengeStore;
  private final RecentLoginGate recentLoginGate;
  private final OldCardRemover oldCardRemover;
  private final AccountMailService accountMailService;
  private final PasskeyRelyingParty relyingParty;
  private final int maxPerUser;
  private final Clock clock;

  public PasskeyService(
      PasskeyCredentialRepository passkeyCredentialRepository,
      UserService userService,
      StepUpService stepUpService,
      WebAuthnVerifier webAuthnVerifier,
      PasskeyChallengeStore challengeStore,
      RecentLoginGate recentLoginGate,
      OldCardRemover oldCardRemover,
      AccountMailService accountMailService,
      PasskeyRelyingParty relyingParty,
      TrupassProperties properties,
      Clock clock) {
    this.passkeyCredentialRepository = passkeyCredentialRepository;
    this.userService = userService;
    this.stepUpService = stepUpService;
    this.webAuthnVerifier = webAuthnVerifier;
    this.challengeStore = challengeStore;
    this.recentLoginGate = recentLoginGate;
    this.oldCardRemover = oldCardRemover;
    this.accountMailService = accountMailService;
    this.relyingParty = relyingParty;
    this.maxPerUser = properties.passkey().maxPerUser();
    this.clock = clock;
  }

  /** 내 패스키를 등록 순으로. 패스키 설정이 없는 서버에서도 동작한다. */
  public PasskeyResDTO.Passkeys list(Long userId) {
    return new PasskeyResDTO.Passkeys(
        passkeyCredentialRepository.findAllByUserIdOrderByIdAsc(userId).stream()
            .map(PasskeyResDTO.Item::of)
            .toList());
  }

  /**
   * 다른 도메인(결제 권한 서명 등)이 패스키 서명을 받을 때 브라우저에 넘길 옵션. 내 패스키를 모두 {@code allowCredentials}에 담는다.
   *
   * <p>challenge는 부르는 쪽이 만들고 저장한다. 난수가 아니라 서명할 원문의 해시처럼 내용에 묶인 바이트를 넘길 수 있다. 검증도 부르는 쪽이 같은
   * challenge로 한다. 이 메서드는 아무것도 저장하지 않는다.
   *
   * @throws GeneralException 패스키 설정이 없으면 {@code PASSKEY503_2}, 등록한 패스키가 없으면 {@code PASSKEY403_1}
   */
  public StepUpResDTO.RequestOptions authenticationOptions(Long userId, byte[] challenge) {
    requireConfigured();
    List<PasskeyCredential> passkeys =
        passkeyCredentialRepository.findAllByUserIdOrderByIdAsc(userId);
    if (passkeys.isEmpty()) {
      throw new GeneralException(PasskeyErrorCode.NO_PASSKEY);
    }
    return new StepUpResDTO.RequestOptions(
        Base64Url.encode(challenge),
        TIMEOUT_MILLIS,
        relyingParty.rpId(),
        passkeys.stream().map(PasskeyResDTO.CredentialDescriptor::of).toList(),
        "required");
  }

  /**
   * 등록 시작. 관문을 통과하면 challenge를 만들어 저장하고 브라우저에 넘길 옵션을 돌려준다.
   *
   * @param headerValue {@code X-Step-Up-Token} 헤더 값. 패스키가 이미 있을 때만 본다
   */
  public PasskeyResDTO.RegistrationOptions registrationOptions(
      Long userId, @Nullable String headerValue) {
    requireConfigured();
    UserResDTO.Me me = userService.getMe(userId);
    List<PasskeyCredential> existing =
        passkeyCredentialRepository.findAllByUserIdOrderByIdAsc(userId);
    if (existing.size() >= maxPerUser) {
      throw new GeneralException(PasskeyErrorCode.LIMIT_EXCEEDED);
    }
    PasskeyChallengeStore.Gate gate;
    if (existing.isEmpty()) {
      if (!recentLoginGate.passes(userId)) {
        throw new GeneralException(PasskeyErrorCode.RECENT_LOGIN_REQUIRED);
      }
      gate = PasskeyChallengeStore.Gate.RECENT_LOGIN;
    } else {
      stepUpService.require(userId, StepUpAction.PASSKEY_REGISTER, null, headerValue);
      gate = PasskeyChallengeStore.Gate.STEP_UP;
    }
    // 한 사용자의 패스키는 모두 같은 user handle을 쓴다. 그래야 인증기가 같은 계정으로 묶는다.
    String userHandle = existing.isEmpty() ? Base64Url.random32() : existing.get(0).getUserHandle();
    String challenge = Base64Url.random32();
    String sessionId = LoginSessions.id();
    challengeStore.saveRegistration(
        userId, new PasskeyChallengeStore.Registration(challenge, userHandle, sessionId, gate));
    return new PasskeyResDTO.RegistrationOptions(
        new PasskeyResDTO.CreationOptions(
            new PasskeyResDTO.RelyingParty(relyingParty.rpId(), relyingParty.rpName()),
            new PasskeyResDTO.UserEntity(userHandle, accountName(me), displayName(me)),
            challenge,
            List.of(
                new PasskeyResDTO.CredentialParameter(PUBLIC_KEY, ALG_ES256),
                new PasskeyResDTO.CredentialParameter(PUBLIC_KEY, ALG_RS256)),
            TIMEOUT_MILLIS,
            existing.stream().map(PasskeyResDTO.CredentialDescriptor::of).toList(),
            new PasskeyResDTO.AuthenticatorSelection("preferred", false, "required"),
            "none"),
        challengeStore.ttl().toSeconds());
  }

  /**
   * 등록 완료. 브라우저의 응답을 검증하고 패스키를 저장한다. challenge는 성공하든 실패하든 한 번만 쓴다.
   *
   * <p>첫 패스키인데 예전 카드가 남아 있으면(마지막 패스키를 지운 회원) 저장하기 전에 카드와 결제 권한을 없애고({@link OldCardRemover}) 메일로
   * 알린다. 결제사가 카드를 지우지 못하면 패스키도 만들지 않는다.
   */
  public PasskeyResDTO.Item verifyRegistration(Long userId, JsonNode credential) {
    requireConfigured();
    userService.getMe(userId);
    // 형식이 틀린 요청은 challenge를 소모하지 않는다.
    String json = CredentialJson.registration(credential);
    String sessionId = LoginSessions.id();
    PasskeyChallengeStore.Registration challenge =
        challengeStore
            .takeRegistration(userId)
            .filter(stored -> stored.sessionId().equals(sessionId))
            .orElseThrow(() -> new GeneralException(PasskeyErrorCode.CHALLENGE_NOT_FOUND));

    WebAuthnClientDTO.RegisteredCredential registered;
    try {
      registered =
          webAuthnVerifier.verifyRegistration(
              json, PasskeyChallengeStore.challengeBytes(challenge.challenge()));
    } catch (GeneralException e) {
      log.warn("패스키 등록 검증 실패. userId={}", userId);
      throw e;
    }

    long count = passkeyCredentialRepository.countByUserId(userId);
    if (count >= maxPerUser) {
      throw new GeneralException(PasskeyErrorCode.LIMIT_EXCEEDED);
    }
    // 검증된 최근 로그인으로 받은 challenge로는 첫 패스키만 만들 수 있다.
    if (challenge.gate() == PasskeyChallengeStore.Gate.RECENT_LOGIN && count != 0) {
      throw new GeneralException(PasskeyErrorCode.CHALLENGE_NOT_FOUND);
    }
    if (registered.credentialId().length() > CREDENTIAL_ID_MAX
        || registered.attestedCredentialData().length() > ATTESTED_CREDENTIAL_DATA_MAX) {
      log.warn("패스키 등록 실패: credential 이 저장할 수 있는 길이를 넘는다. userId={}", userId);
      throw new GeneralException(PasskeyErrorCode.VERIFICATION_FAILED);
    }
    if (passkeyCredentialRepository.existsByCredentialId(registered.credentialId())) {
      throw new GeneralException(PasskeyErrorCode.ALREADY_REGISTERED);
    }
    int removedCards =
        challenge.gate() == PasskeyChallengeStore.Gate.RECENT_LOGIN
            ? oldCardRemover.remove(userId)
            : 0;
    PasskeyCredential saved;
    try {
      saved =
          passkeyCredentialRepository.saveAndFlush(
              new PasskeyCredential(
                  userId,
                  registered.credentialId(),
                  challenge.userHandle(),
                  registered.attestedCredentialData(),
                  registered.signCount(),
                  registered.uvInitialized(),
                  registered.backupEligible(),
                  registered.backedUp(),
                  registered.transports(),
                  clock.instant()));
    } catch (DataIntegrityViolationException e) {
      // 같은 credential 을 동시에 두 번 등록했다(credential_id unique).
      throw new GeneralException(PasskeyErrorCode.ALREADY_REGISTERED, e);
    }
    log.info("패스키 등록 userId={}, passkeyId={}, gate={}", userId, saved.getId(), challenge.gate());
    if (removedCards > 0) {
      log.info("첫 패스키를 등록해 예전 카드를 지움 userId={}, cards={}", userId, removedCards);
      mailCardsRemoved(userId, saved.getCreatedAt());
    }
    return PasskeyResDTO.Item.of(saved);
  }

  private void mailCardsRemoved(Long userId, Instant registeredAt) {
    try {
      accountMailService.send(
          userId,
          new AccountMailService.Notice(
              "새 패스키를 등록했습니다",
              "등록한 패스키가 하나도 없는 상태에서 새로 등록해, 안전을 위해 예전 카드를 지우고 결제 권한을 폐기했습니다. 다시 결제하려면 카드를 새로 등록해"
                  + " 주세요.",
              List.of(
                  new AccountMailService.Fact(
                      "등록한 시각", PasskeyResetService.SEOUL_TIME.format(registeredAt))),
              "직접 한 일이 아니라면 Google 계정의 비밀번호를 바꿔 주세요."));
    } catch (GeneralException e) {
      // 등록은 이미 끝났다. 카드가 지워진 것은 화면에서도 보인다.
      log.warn("새 패스키 등록 메일을 보내지 못했다. userId={}", userId, e);
    }
  }

  /** 삭제. 재확인은 controller가 먼저 한다. 마지막 하나도 지울 수 있다. 그때 남은 카드는 새 패스키를 등록할 때 없앤다. */
  public void delete(Long userId, Long passkeyId) {
    if (passkeyCredentialRepository.deleteByIdAndUserId(passkeyId, userId) == 0) {
      throw new GeneralException(PasskeyErrorCode.PASSKEY_NOT_FOUND);
    }
    // 진행 중이던 등록 · 재확인은 버린다. 이 패스키로 받아 둔 재확인 토큰은 require가 걸러 낸다.
    challengeStore.discardAll(userId);
    log.info("패스키 삭제 userId={}, passkeyId={}", userId, passkeyId);
  }

  /** 탈퇴하면 그 회원의 패스키를 모두 지운다. 탈퇴 트랜잭션 안에서 돈다. */
  @EventListener
  @Transactional
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    passkeyCredentialRepository.deleteAllByUserId(event.userId());
  }

  /** 탈퇴가 커밋된 뒤 진행 중이던 challenge를 버린다. 커밋 뒤라서 Redis 호출이 DB 트랜잭션 밖이다. */
  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void discardChallenges(UserWithdrawnEvent event) {
    challengeStore.discardAll(event.userId());
  }

  private void requireConfigured() {
    if (!relyingParty.isConfigured()) {
      throw new GeneralException(PasskeyErrorCode.NOT_CONFIGURED);
    }
  }

  /** 인증기가 계정을 구분해 보여 주는 이름. 이메일이다. */
  private static String accountName(UserResDTO.Me me) {
    return me.email() == null || me.email().isBlank() ? displayName(me) : me.email();
  }

  /** 인증기 화면에 보이는 이름. 닉네임 → 이름 → 이메일 순으로 처음 있는 값. */
  private static String displayName(UserResDTO.Me me) {
    return Stream.of(me.nickname(), me.name(), me.email())
        .filter(value -> value != null && !value.isBlank())
        .findFirst()
        .orElse("Trupass");
  }
}
