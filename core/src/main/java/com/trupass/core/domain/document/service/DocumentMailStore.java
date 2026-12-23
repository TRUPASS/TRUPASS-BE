package com.trupass.core.domain.document.service;

import com.trupass.core.domain.checkout.event.CheckoutCancelledEvent;
import com.trupass.core.domain.checkout.event.CheckoutCompletedEvent;
import com.trupass.core.domain.document.client.dto.MailClientResDTO;
import com.trupass.core.domain.document.entity.DocumentMail;
import com.trupass.core.domain.document.entity.enums.MailReason;
import com.trupass.core.domain.document.entity.enums.MailStatus;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.document.repository.DocumentMailRepository;
import com.trupass.core.domain.trip.event.DepartureReminderEvent;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 메일 발송 대기열. 짧은 트랜잭션만 열고 메일은 보내지 않는다. 보내는 것은 {@link DocumentMailSender}가 이 메서드들 사이에서 한다. */
@Component
class DocumentMailStore {
  /** 보내기 시작한 메일을 맡는 시간. 발송 서비스 호출 제한(30초)보다 길어야 한다. */
  static final Duration LEASE = Duration.ofMinutes(2);

  /** 실패한 뒤 다시 보내기까지 기다리는 시간. 모두 쓰면 포기한다. */
  static final List<Duration> BACKOFF =
      List.of(
          Duration.ofMinutes(1),
          Duration.ofMinutes(5),
          Duration.ofMinutes(30),
          Duration.ofHours(2));

  static final int RESENDS_PER_DAY = 5;
  private static final int BATCH = 20;

  /** 맡지 못한 메일을 미루는 시간. */
  static final Duration POSTPONE = Duration.ofMinutes(10);

  private static final Set<MailReason> REMINDERS =
      EnumSet.of(MailReason.REMIND_WEEK, MailReason.REMIND_DAY);

  /** 맡은 메일. {@code attempt}가 그대로인 동안만 결과를 적을 수 있다. */
  record Claim(Long mailId, Long checkoutId, Long userId, MailReason reason, int attempt) {}

  private final DocumentMailRepository repository;
  private final UserService userService;
  private final Clock clock;

  DocumentMailStore(DocumentMailRepository repository, UserService userService, Clock clock) {
    this.repository = repository;
    this.userService = userService;
    this.clock = clock;
  }

  /** 주문을 완료로 닫는 트랜잭션에 확정 메일을 함께 적는다. 둘 다 남거나 둘 다 남지 않는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onCheckoutCompleted(CheckoutCompletedEvent event) {
    repository.enqueue(
        event.checkoutId(), event.userId(), MailReason.CONFIRMED.name(), clock.instant());
  }

  /** 취소를 끝내는 트랜잭션에 취소 메일을 함께 적는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onCheckoutCancelled(CheckoutCancelledEvent event) {
    repository.enqueue(
        event.checkoutId(), event.userId(), MailReason.CANCELLED.name(), clock.instant());
  }

  /** 출발 전 안내를 적는 트랜잭션에 안내 메일을 함께 적는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onDepartureReminder(DepartureReminderEvent event) {
    MailReason reason =
        switch (event.timing()) {
          case WITHIN_WEEK -> MailReason.REMIND_WEEK;
          case TOMORROW -> MailReason.REMIND_DAY;
        };
    repository.enqueue(event.checkoutId(), event.userId(), reason.name(), clock.instant());
  }

  /** 가장 최근 문서 메일(출발 전 안내는 뺀다). 이 기능 전에 완료된 주문은 없다. */
  @Transactional(readOnly = true)
  public Optional<DocumentMail> latest(Long checkoutId) {
    return repository.findLatestDocumentMail(checkoutId, REMINDERS);
  }

  /**
   * 다시 보낼 메일을 적는다. 이미 보낼 메일이 있으면 새로 적지 않고 그것을 돌려준다.
   *
   * <p>회원 행을 먼저 잠가 같은 회원의 요청을 한 줄로 세운다. 잠그지 않으면 횟수를 센 뒤 다른 요청이 적은 메일이 바로 보내져 한도를 넘길 수 있다.
   *
   * @throws GeneralException 24시간 안에 이미 {@value #RESENDS_PER_DAY}번 다시 보냈으면 {@code DOCUMENT429_1}
   */
  @Transactional
  public DocumentMail requestResend(Long userId, Long checkoutId) {
    userService.lockActiveUser(userId);
    Instant now = clock.instant();
    Optional<DocumentMail> latest = repository.findLatestDocumentMail(checkoutId, REMINDERS);
    if (latest.isPresent() && latest.get().getStatus() == MailStatus.PENDING) {
      return latest.get();
    }
    if (repository.countResends(checkoutId, now.minus(Duration.ofDays(1))) >= RESENDS_PER_DAY) {
      throw new GeneralException(DocumentErrorCode.RESEND_LIMIT);
    }
    // 주문이 막 완료돼 확정 메일이 먼저 들어갔으면 적지 않고 그것을 읽는다.
    repository.enqueue(checkoutId, userId, MailReason.RESEND.name(), now);
    return repository.findLatestDocumentMail(checkoutId, REMINDERS).orElseThrow();
  }

  @Transactional(readOnly = true)
  public List<Long> due() {
    return repository.findDue(clock.instant(), Limit.of(BATCH));
  }

  /** 보낼 차례면 맡는다. 다른 실행자가 먼저 맡았거나 이미 끝났으면 비어 있다. */
  @Transactional
  public Optional<Claim> claim(Long mailId) {
    Instant now = clock.instant();
    DocumentMail mail = repository.findByIdForUpdate(mailId).orElse(null);
    if (mail == null || !mail.isDue(now)) {
      return Optional.empty();
    }
    if (mail.getAttempts() > BACKOFF.size()) {
      // 마지막 시도 중에 서버가 꺼졌다.
      mail.failed(DocumentErrorCode.MAIL_UNAVAILABLE.getCode(), now);
      return Optional.empty();
    }
    mail.startAttempt(now.plus(LEASE));
    return Optional.of(
        new Claim(
            mail.getId(),
            mail.getCheckoutId(),
            mail.getUserId(),
            mail.getReason(),
            mail.getAttempts()));
  }

  /** 맡지 못한 메일을 뒤로 미룬다. 먼저 온 차례에 남아 있으면 뒤의 메일이 묶음에 들지 못한다. */
  @Transactional
  public void postpone(Long mailId) {
    repository.postpone(mailId, clock.instant().plus(POSTPONE));
  }

  @Transactional
  public void sent(Claim claim, MailClientResDTO.Accepted accepted) {
    owned(claim)
        .ifPresent(m -> m.sent(accepted.messageId(), accepted.delivered(), clock.instant()));
  }

  /**
   * 나중에 다시 보내게 하거나, 시도를 다 썼으면 포기한다.
   *
   * @return 포기했으면 true
   */
  @Transactional
  public boolean retryLater(Claim claim, String errorCode) {
    Instant now = clock.instant();
    if (claim.attempt() > BACKOFF.size()) {
      owned(claim).ifPresent(m -> m.failed(errorCode, now));
      return true;
    }
    owned(claim).ifPresent(m -> m.retryAt(now.plus(BACKOFF.get(claim.attempt() - 1)), errorCode));
    return false;
  }

  @Transactional
  public void failed(Claim claim, String errorCode) {
    owned(claim).ifPresent(m -> m.failed(errorCode, clock.instant()));
  }

  private Optional<DocumentMail> owned(Claim claim) {
    return repository.findByIdForUpdate(claim.mailId()).filter(m -> m.isOwnedBy(claim.attempt()));
  }
}
