package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.document.service.AccountMailService;
import com.trupass.core.domain.mandate.service.MandateRevokeService;
import com.trupass.core.domain.passkey.dto.PasskeyResDTO;
import com.trupass.core.domain.passkey.entity.PasskeyReset;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.PasskeyRelyingParty;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 패스키를 모두 잃은 사용자의 초기화(U303).
 *
 * <p>본인 확인은 Google 로그인뿐이라, Google 계정을 빼앗긴 경우를 막는 장치를 겹쳐 둔다. 요청하면 메일과 알림으로 알리고 {@code
 * trupass.passkey.reset.wait-time}(72시간) 동안 기다린다. 그동안 어느 기기에서든 취소할 수 있고, 등록된 패스키를 한 번이라도 쓰면 잃어버린 것이
 * 아니므로 저절로 취소된다. 초기화할 때는 결제 권한을 폐기하고 카드를 지워, 새 패스키로 예전 카드를 쓸 수 없게 한다.
 */
@Service
public class PasskeyResetService {
  private static final Logger log = LoggerFactory.getLogger(PasskeyResetService.class);
  private static final DateTimeFormatter SEOUL_TIME =
      DateTimeFormatter.ofPattern("yyyy년 M월 d일 HH:mm").withZone(ZoneId.of("Asia/Seoul"));

  private final PasskeyResetStore store;
  private final PasskeyCredentialRepository passkeyCredentialRepository;
  private final UserService userService;
  private final RecentLoginGate recentLoginGate;
  private final PasskeyChallengeStore challengeStore;
  private final MandateRevokeService mandateRevokeService;
  private final PaymentMethodService paymentMethodService;
  private final AccountMailService accountMailService;
  private final PasskeyRelyingParty relyingParty;
  private final Duration wait;
  private final Duration window;
  private final boolean mailRequired;
  private final Clock clock;

  public PasskeyResetService(
      PasskeyResetStore store,
      PasskeyCredentialRepository passkeyCredentialRepository,
      UserService userService,
      RecentLoginGate recentLoginGate,
      PasskeyChallengeStore challengeStore,
      MandateRevokeService mandateRevokeService,
      PaymentMethodService paymentMethodService,
      AccountMailService accountMailService,
      PasskeyRelyingParty relyingParty,
      TrupassProperties properties,
      Clock clock) {
    this.store = store;
    this.passkeyCredentialRepository = passkeyCredentialRepository;
    this.userService = userService;
    this.recentLoginGate = recentLoginGate;
    this.challengeStore = challengeStore;
    this.mandateRevokeService = mandateRevokeService;
    this.paymentMethodService = paymentMethodService;
    this.accountMailService = accountMailService;
    this.relyingParty = relyingParty;
    this.wait = properties.passkey().reset().waitTime();
    this.window = properties.passkey().reset().window();
    this.mailRequired = properties.passkey().reset().mailRequired();
    this.clock = clock;
  }

  /** 지금 상태. 패스키 설정이 없는 서버에서도 동작한다. */
  public PasskeyResDTO.Reset state(Long userId) {
    return view(store.open(userId));
  }

  /**
   * 초기화를 요청한다. 안내 메일을 발송 서비스가 받은 뒤에만 요청을 적는다. 이미 요청해 두었으면 그것을 돌려주고 메일을 다시 보내지 않는다.
   *
   * @throws GeneralException 초기화를 열지 않은 서버면 {@code PASSKEY503_3}, 등록한 패스키가 없으면 {@code
   *     PASSKEY403_1}, 방금 Google로 로그인한 세션이 아니면 {@code PASSKEY403_7}, 하루 한도를 넘으면 {@code
   *     PASSKEY429_1}, 메일을 보내지 못하면 {@code PASSKEY503_4}
   */
  public PasskeyResDTO.Reset request(Long userId) {
    if (!available()) {
      throw new GeneralException(PasskeyErrorCode.RESET_UNAVAILABLE);
    }
    userService.getMe(userId);
    if (!passkeyCredentialRepository.existsByUserId(userId)) {
      throw new GeneralException(PasskeyErrorCode.NO_PASSKEY);
    }
    requireRecentLogin(userId);
    Optional<PasskeyReset> existing = store.open(userId);
    if (existing.isPresent()) {
      return view(existing);
    }
    Instant now = clock.instant();
    store.requireUnderLimit(userId, now);
    Instant availableAt = now.plus(wait);
    PasskeyReset reset = new PasskeyReset(userId, now, availableAt, availableAt.plus(window));
    try {
      accountMailService.send(
          userId,
          new AccountMailService.Notice(
              "패스키 초기화를 요청했습니다",
              "아래 시각이 되면 다시 로그인해 초기화를 끝낼 수 있습니다. 초기화하면 등록한 패스키와 카드가 모두 지워지고 결제 권한이 폐기됩니다.",
              List.of(
                  new AccountMailService.Fact("요청한 시각", SEOUL_TIME.format(now)),
                  new AccountMailService.Fact(
                      "초기화할 수 있는 시각",
                      SEOUL_TIME.format(availableAt)
                          + "부터 "
                          + SEOUL_TIME.format(reset.getExpiresAt())
                          + "까지")),
              "직접 요청하지 않았다면 지금 Trupass에 로그인해 패스키 초기화를 취소하고, Google 계정의 비밀번호를 바꿔 주세요. 등록한 패스키로 한 번 "
                  + "인증해도 요청이 취소됩니다."));
    } catch (GeneralException e) {
      log.warn("패스키 초기화 안내 메일을 보내지 못했다. 요청을 받지 않는다. userId={}", userId, e);
      throw new GeneralException(PasskeyErrorCode.RESET_MAIL_FAILED, e);
    }
    PasskeyReset saved = store.request(reset, userId);
    log.info("패스키 초기화 요청 userId={}, resetId={}", userId, saved.getId());
    return view(Optional.of(saved));
  }

  /** 요청을 취소한다. 로그인만 되어 있으면 된다(빼앗으려는 쪽이 취소해도 잃을 것이 없다). 요청이 없어도 성공이다. */
  public PasskeyResDTO.Reset cancel(Long userId) {
    if (store.cancel(userId, "USER")) {
      log.info("패스키 초기화 취소 userId={}", userId);
    }
    return view(Optional.empty());
  }

  /**
   * 기다린 뒤 초기화를 끝낸다. 결제 권한 → 카드 → 패스키 순으로 없앤다. 카드는 결제사에서도 지워야 해서, 결제사가 실패하면 패스키는 그대로 남고 다시 부르면 된다.
   *
   * @throws GeneralException 방금 Google로 로그인한 세션이 아니면 {@code PASSKEY403_7}, 요청이 없거나 기한이 지났으면 {@code
   *     PASSKEY404_2}, 아직 기다려야 하면 {@code PASSKEY409_3}
   */
  public void complete(Long userId) {
    if (!relyingParty.isConfigured()) {
      throw new GeneralException(PasskeyErrorCode.NOT_CONFIGURED);
    }
    userService.getMe(userId);
    requireRecentLogin(userId);
    store.requireReady(userId);

    mandateRevokeService.revokeActive(userId);
    for (Long paymentMethodId : paymentMethodService.activeCardIds(userId)) {
      try {
        paymentMethodService.delete(userId, paymentMethodId);
      } catch (GeneralException e) {
        if (e.getErrorCode() != PaymentErrorCode.PAYMENT_METHOD_NOT_FOUND) {
          throw e;
        }
      }
    }
    int deleted = store.complete(userId);
    // 진행 중이던 등록 · 재확인은 버린다. 지운 패스키로 받아 둔 재확인 토큰은 require가 걸러 낸다.
    challengeStore.discardAll(userId);
    log.info("패스키 초기화 완료 userId={}, passkeys={}", userId, deleted);
    try {
      accountMailService.send(
          userId,
          new AccountMailService.Notice(
              "패스키를 초기화했습니다",
              "등록한 패스키와 카드를 모두 지우고 결제 권한을 폐기했습니다. 다시 결제하려면 패스키와 카드를 새로 등록해 주세요.",
              List.of(new AccountMailService.Fact("초기화한 시각", SEOUL_TIME.format(clock.instant()))),
              "직접 한 일이 아니라면 Google 계정의 비밀번호를 바꿔 주세요."));
    } catch (GeneralException e) {
      // 초기화는 이미 끝났다. 앱 알림은 남아 있다.
      log.warn("패스키 초기화 완료 메일을 보내지 못했다. userId={}", userId, e);
    }
  }

  private void requireRecentLogin(Long userId) {
    if (!recentLoginGate.passes(userId)) {
      throw new GeneralException(PasskeyErrorCode.RECENT_LOGIN_REQUIRED_FOR_RESET);
    }
  }

  /** 메일이 실제로 나가지 않는 서버에서는 주인이 요청을 알 길이 없으므로 닫아 둔다. */
  private boolean available() {
    return relyingParty.isConfigured() && (!mailRequired || accountMailService.deliversForReal());
  }

  private PasskeyResDTO.Reset view(Optional<PasskeyReset> open) {
    Instant now = clock.instant();
    PasskeyResDTO.ResetStatus status =
        open.map(r ->
                r.isReady(now)
                    ? PasskeyResDTO.ResetStatus.READY
                    : PasskeyResDTO.ResetStatus.WAITING)
            .orElse(PasskeyResDTO.ResetStatus.NONE);
    return new PasskeyResDTO.Reset(
        available(),
        status,
        open.map(PasskeyReset::getRequestedAt).orElse(null),
        open.map(PasskeyReset::getAvailableAt).orElse(null),
        open.map(PasskeyReset::getExpiresAt).orElse(null));
  }
}
