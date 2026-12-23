package com.trupass.core.domain.passkey.service;

import com.trupass.core.domain.passkey.entity.PasskeyReset;
import com.trupass.core.domain.passkey.entity.enums.PasskeyResetStatus;
import com.trupass.core.domain.passkey.event.PasskeyResetNoticeEvent;
import com.trupass.core.domain.passkey.event.PasskeyResetNoticeEvent.Stage;
import com.trupass.core.domain.passkey.exception.PasskeyErrorCode;
import com.trupass.core.domain.passkey.repository.PasskeyCredentialRepository;
import com.trupass.core.domain.passkey.repository.PasskeyResetRepository;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 패스키 초기화 요청을 적고 읽는다. 메일 · 결제사 호출은 {@link PasskeyResetService}가 트랜잭션 밖에서 한다. */
@Component
class PasskeyResetStore {
  static final int REQUESTS_PER_DAY = 3;

  private final PasskeyResetRepository resetRepository;
  private final PasskeyCredentialRepository passkeyCredentialRepository;
  private final UserService userService;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  PasskeyResetStore(
      PasskeyResetRepository resetRepository,
      PasskeyCredentialRepository passkeyCredentialRepository,
      UserService userService,
      ApplicationEventPublisher events,
      Clock clock) {
    this.resetRepository = resetRepository;
    this.passkeyCredentialRepository = passkeyCredentialRepository;
    this.userService = userService;
    this.events = events;
    this.clock = clock;
  }

  /** 살아 있는 요청. 기한이 지난 것은 없는 것으로 본다. */
  @Transactional(readOnly = true)
  public Optional<PasskeyReset> open(Long userId) {
    return resetRepository
        .findByUserIdAndStatus(userId, PasskeyResetStatus.REQUESTED)
        .filter(reset -> reset.isOpen(clock.instant()));
  }

  /**
   * @throws GeneralException 24시간 안에 이미 {@value #REQUESTS_PER_DAY}번 요청했으면 {@code PASSKEY429_1}
   */
  @Transactional(readOnly = true)
  public void requireUnderLimit(Long userId, Instant now) {
    if (resetRepository.countByUserIdAndRequestedAtAfter(userId, now.minus(Duration.ofDays(1)))
        >= REQUESTS_PER_DAY) {
      throw new GeneralException(PasskeyErrorCode.RESET_LIMIT);
    }
  }

  /** 요청을 적는다. 그사이 다른 요청이 먼저 적혔으면 그것을 돌려준다. 회원 행을 잠가 한 줄로 세운다. */
  @Transactional
  public PasskeyReset request(PasskeyReset reset, Long userId) {
    userService.lockActiveUser(userId);
    Instant now = clock.instant();
    Optional<PasskeyReset> existing = resetRepository.findOpenForUpdate(userId);
    if (existing.isPresent()) {
      if (existing.get().isOpen(now)) {
        return existing.get();
      }
      existing.get().expire(now);
      // 열린 요청은 하나뿐이라는 제약이 있어 먼저 닫는다.
      resetRepository.flush();
    }
    PasskeyReset saved = resetRepository.save(reset);
    events.publishEvent(new PasskeyResetNoticeEvent(userId, Stage.REQUESTED));
    return saved;
  }

  /** 열린 요청을 취소한다. 없으면 아무것도 하지 않는다. */
  public boolean cancel(Long userId, String reason) {
    return resetRepository.cancelOpen(userId, reason, clock.instant()) > 0;
  }

  /**
   * @throws GeneralException 살아 있는 요청이 없으면 {@code PASSKEY404_2}, 아직 기다려야 하면 {@code PASSKEY409_3}
   */
  @Transactional(readOnly = true)
  public void requireReady(Long userId) {
    ready(resetRepository.findByUserIdAndStatus(userId, PasskeyResetStatus.REQUESTED));
  }

  /** 패스키를 모두 지우고 요청을 끝낸다. 그사이 취소됐으면 아무것도 지우지 않는다. */
  @Transactional
  public int complete(Long userId) {
    userService.lockActiveUser(userId);
    PasskeyReset reset = ready(resetRepository.findOpenForUpdate(userId));
    reset.complete(clock.instant());
    events.publishEvent(new PasskeyResetNoticeEvent(userId, Stage.COMPLETED));
    return passkeyCredentialRepository.deleteAllByUserId(userId);
  }

  /** 탈퇴하면 열린 요청을 닫는다. 탈퇴 트랜잭션 안에서 돈다. */
  @EventListener
  @Transactional
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    cancel(event.userId(), "WITHDRAWN");
  }

  private PasskeyReset ready(Optional<PasskeyReset> found) {
    Instant now = clock.instant();
    PasskeyReset reset =
        found
            .filter(r -> r.isOpen(now))
            .orElseThrow(() -> new GeneralException(PasskeyErrorCode.RESET_NOT_FOUND));
    if (!reset.isReady(now)) {
      throw new GeneralException(PasskeyErrorCode.RESET_WAITING);
    }
    return reset;
  }
}
