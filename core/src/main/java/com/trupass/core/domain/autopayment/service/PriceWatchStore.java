package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
import com.trupass.core.domain.autopayment.event.PriceWatchEndedEvent;
import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.autopayment.repository.AutoPaymentRepository;
import com.trupass.core.domain.autopayment.repository.PriceWatchRepository;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.event.SearchFinishedEvent;
import com.trupass.core.domain.search.service.SearchWatchService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 조건부 자동 결제 예약을 저장하고 상태를 바꾼다. 짧은 트랜잭션만 열고 외부 호출은 하지 않는다. 상태를 바꾸는 메서드는 줄을 잠그고 지금 상태를 다시 본다.
 *
 * <p>자동 결제 줄도 함께 잠글 때는 언제나 자동 결제를 먼저 잠근다.
 */
@Component
class PriceWatchStore {
  private static final Logger log = LoggerFactory.getLogger(PriceWatchStore.class);

  /** 아직 끝나지 않았다. 한 사람에 하나뿐이다(DB 부분 유니크 인덱스). */
  private static final Set<PriceWatchStatus> ACTIVE =
      EnumSet.of(PriceWatchStatus.WATCHING, PriceWatchStatus.SEARCHING, PriceWatchStatus.BUYING);

  private static final int LIST_SIZE = 20;
  private static final int BATCH = 50;

  private final PriceWatchRepository repository;
  private final AutoPaymentRepository autoPaymentRepository;
  private final SearchWatchService searchWatchService;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  PriceWatchStore(
      PriceWatchRepository repository,
      AutoPaymentRepository autoPaymentRepository,
      SearchWatchService searchWatchService,
      ApplicationEventPublisher events,
      Clock clock) {
    this.repository = repository;
    this.autoPaymentRepository = autoPaymentRepository;
    this.searchWatchService = searchWatchService;
    this.events = events;
    this.clock = clock;
  }

  /** 회원 행은 부르는 쪽이 이미 잠갔다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean watching(Long userId) {
    return repository.existsByUserIdAndStatusIn(userId, ACTIVE);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public PriceWatch register(PriceWatch watch) {
    return repository.save(watch);
  }

  @Transactional(readOnly = true)
  public List<PriceWatch> list(Long userId) {
    return repository.findByUserIdOrderByIdDesc(userId, Limit.of(LIST_SIZE));
  }

  /**
   * 사용자가 멈춘다. 이미 끝났으면 그대로 둔다. 자동 결제로 넘긴 뒤({@code BUYING})면 바꾸지 않고 돌려준다. 그때는 자동 결제를 멈춰야 한다.
   *
   * @throws GeneralException 내 것이 아니면 {@code AUTOPAY404_3}
   */
  @Transactional
  public PriceWatch cancelByUser(Long userId, Long priceWatchId) {
    PriceWatch watch =
        repository
            .findByIdForUpdate(priceWatchId)
            .filter(w -> w.getUserId().equals(userId))
            .orElseThrow(() -> new GeneralException(AutoPaymentErrorCode.PRICE_WATCH_NOT_FOUND));
    if (watch.getStatus().active() && watch.getStatus() != PriceWatchStatus.BUYING) {
      stop(watch, AutoPaymentReason.USER, clock.instant());
    }
    return watch;
  }

  /** 이 예약이 넘겨 아직 결제하지 않은 자동 결제. */
  @Transactional(readOnly = true)
  public Optional<AutoPayment> handedOver(PriceWatch watch) {
    return autoPaymentRepository
        .findByUserIdAndStatusIn(watch.getUserId(), AutoPaymentStore.ACTIVE)
        .filter(payment -> watch.getId().equals(payment.getPriceWatchId()));
  }

  /** 탈퇴하면 멈추고 여행자 번호를 지운다. 탈퇴 트랜잭션 안에서 부른다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void withdraw(Long userId) {
    repository
        .findByUserIdForUpdate(userId, ACTIVE)
        .filter(watch -> watch.getStatus() != PriceWatchStatus.BUYING)
        .ifPresent(watch -> stop(watch, AutoPaymentReason.WITHDRAWN, clock.instant()));
    repository.clearPersonal(userId);
  }

  /** 정한 시각이 된 예약의 번호를 이른 것부터. {@code status}는 WATCHING(회차를 시작할 차례)이나 SEARCHING(포기할 차례)이다. */
  @Transactional(readOnly = true)
  public List<Long> due(PriceWatchStatus status) {
    return repository.findDue(Set.of(status), clock.instant(), Limit.of(BATCH));
  }

  @Transactional(readOnly = true)
  public Optional<PriceWatch> find(Long priceWatchId) {
    return repository.findById(priceWatchId);
  }

  /** 이 자동 결제를 이때 결제하면 동의하지 않은 밤에 결제하게 되는가. 검색할 때 켠 자동 결제는 막지 않는다. */
  @Transactional(readOnly = true)
  public boolean nightBlocked(AutoPayment payment, Instant payAt) {
    return payment.getPriceWatchId() != null
        && repository.findById(payment.getPriceWatchId()).orElseThrow().nightBlocked(payAt);
  }

  /**
   * 결제 직전에, 사용자가 서명한 조건대로 결제하는지 본다. 승인 트랜잭션 안에서 자동 결제 줄을 잠근 뒤 부른다. 검색할 때 켠 자동 결제는 보지 않는다.
   *
   * @return 결제하면 안 되는 까닭
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<AutoPaymentReason> refusal(AutoPayment payment) {
    if (payment.getPriceWatchId() == null) {
      return Optional.empty();
    }
    PriceWatch watch = repository.findByIdForUpdate(payment.getPriceWatchId()).orElseThrow();
    Instant now = clock.instant();
    if (!PriceWatchPayload.signedAsIs(watch) || !within(watch, payment, now)) {
      log.error("price watch {} does not match the signed terms, not paying", watch.getId());
      return Optional.of(AutoPaymentReason.TERMS_NOT_SIGNED);
    }
    // 예정 시각은 낮이었어도 서버가 꺼져 있다가 밤에 다시 떴을 수 있다.
    return watch.nightBlocked(now)
        ? Optional.of(AutoPaymentReason.NIGHT_NOT_AGREED)
        : Optional.empty();
  }

  /** 금액 · 여행자 · 기다린 시간이 서명한 조건 안에 있는가. */
  private static boolean within(PriceWatch watch, AutoPayment payment, Instant now) {
    return payment.getAmount() != null
        && payment.getAmount() <= watch.getTarget().amount()
        && watch.getTarget().currency().equals(payment.getCurrency())
        && payment.getTravelerIds().equals(watch.getTravelerIds())
        && payment.getNoticeSentAt() != null
        && !now.isBefore(
            payment.getNoticeSentAt().plus(Duration.ofMinutes(watch.getWaitMinutes())));
  }

  /**
   * 차례가 된 예약의 다음 일을 한다. 기한이 지났으면 끝내고, 끝나지 않는 회차는 포기하고, 아니면 이번 회차의 검색을 시작한다.
   *
   * <p>줄을 잠그고 차례를 다시 보므로 서버 여러 대가 함께 불러도 한 대만 시작한다. 검색과 회차를 한 트랜잭션에 적어, 어디서 꺼져도 회차 없는 검색이나 검색 없는
   * 회차가 남지 않는다.
   *
   * @return 검색을 시작했으면 true. 자리가 없으면 차례를 그대로 두고 다음 주기에 다시 본다
   */
  @Transactional
  public boolean advance(Long priceWatchId) {
    PriceWatch watch = repository.findByIdForUpdate(priceWatchId).orElseThrow();
    Instant now = clock.instant();
    if (!watch.due(now)) {
      return false;
    }
    if (watch.expired(now)) {
      watch.expire(now);
      announceEnded(watch);
      log.info("price watch {} expired after {} rounds", priceWatchId, watch.getRoundCount());
      return false;
    }
    if (watch.getStatus() == PriceWatchStatus.SEARCHING) {
      log.warn("price watch {} round {} gave up", priceWatchId, watch.getRoundCount());
      watch.waitForNextRound(now);
      return false;
    }
    if (watch.nightBlocked(now)) {
      // 자리를 기다리거나 서버가 꺼져 있어 밤으로 밀렸다. 결제하지 못할 검색에 유료 API를 쓰지 않는다.
      watch.postpone(watch.getSchedule().nextAfter(now), now);
      return false;
    }
    Long searchId =
        searchWatchService
            .start(
                watch.getUserId(),
                watch.getSourceSearchId(),
                watch.getSourceVersionNo(),
                watch.getTarget())
            .orElse(null);
    if (searchId == null) {
      return false;
    }
    watch.searching(searchId, now.plus(PriceWatchPolicy.ROUND_LIMIT), now);
    log.info("price watch {} round {}: search={}", priceWatchId, watch.getRoundCount(), searchId);
    return true;
  }

  /** 회차를 조금 미룬다. 차례에서 빼 두어야 뒤의 예약이 밀리지 않는다. */
  @Transactional
  public void postpone(Long priceWatchId) {
    PriceWatch watch = repository.findByIdForUpdate(priceWatchId).orElseThrow();
    Instant now = clock.instant();
    if (watch.getStatus() == PriceWatchStatus.WATCHING && watch.due(now)) {
      watch.postpone(now.plus(PriceWatchPolicy.POSTPONE), now);
    }
  }

  /** 기다려도 결제할 수 없게 돼 끝낸다. 그사이 상태가 바뀌었으면 아무것도 하지 않는다. */
  @Transactional
  public void fail(Long priceWatchId, AutoPaymentReason reason) {
    PriceWatch watch = repository.findByIdForUpdate(priceWatchId).orElseThrow();
    if (watch.getStatus() != PriceWatchStatus.WATCHING) {
      return;
    }
    watch.fail(reason, clock.instant());
    announceEnded(watch);
    log.info("price watch {} failed: {}", priceWatchId, reason);
  }

  /**
   * 검색 결과를 적는 트랜잭션에 이번 회차의 가격을 함께 적고, 목표가 이하면 자동 결제로 넘긴다. 멈췄거나 포기한 회차의 결과는 쓰지 않는다.
   *
   * <p>여기서 만든 자동 결제를 {@link AutoPaymentStore#onSearchFinished}가 이어받아 견적을 받는다. 그래서 그보다 먼저 돈다. 그다음은
   * 검색할 때 켠 자동 결제와 똑같다.
   */
  @EventListener
  @Order(Ordered.HIGHEST_PRECEDENCE)
  @Transactional(propagation = Propagation.MANDATORY)
  public void onSearchFinished(SearchFinishedEvent event) {
    // 버전 2부터는 사용자가 그 검색에 수정 요청을 보낸 것이다.
    if (event.versionNo() != 1) {
      return;
    }
    // 이미 자동 결제가 있는 검색이면 이 회차는 끝났다. 자동 결제 줄을 먼저 잠가, 멈추기와 잠그는 순서가 엇갈리지 않게 한다.
    if (autoPaymentRepository
        .findBySearchForUpdate(event.searchId(), event.versionNo())
        .isPresent()) {
      return;
    }
    PriceWatch watch =
        repository
            .findByRoundSearchForUpdate(event.searchId())
            .filter(w -> w.getStatus() == PriceWatchStatus.SEARCHING)
            .orElse(null);
    if (watch == null) {
      return;
    }
    Instant now = clock.instant();
    if (event.status() == SearchStatus.FAILED
        && searchWatchService.retryable(event.searchId(), event.versionNo())) {
      watch.waitUntil(now.plus(PriceWatchPolicy.POSTPONE), now);
      return;
    }
    // 제한 시각이 지났으면 아직 포기했다고 적기 전이어도 결과를 쓰지 않는다.
    if (event.status() == SearchStatus.COMPLETED && !watch.due(now)) {
      SearchWatchService.Match match =
          searchWatchService.choose(event.searchId(), event.versionNo(), watch.getTarget());
      watch.checked(match.lowest() == null ? null : match.lowest().amount(), now);
      if (match.matched() && buy(watch, event, now)) {
        return;
      }
    }
    watch.waitForNextRound(now);
  }

  /** 자동 결제로 넘긴다. 그사이 기한이 지났거나, 동의하지 않은 밤이 됐거나, 사용자가 다른 자동 결제를 켰으면 넘기지 않고 false를 돌려준다. */
  private boolean buy(PriceWatch watch, SearchFinishedEvent event, Instant now) {
    if (watch.expired(now)
        || watch.nightBlocked(now.plus(Duration.ofMinutes(watch.getWaitMinutes())))
        || autoPaymentRepository
            .findByUserIdAndStatusIn(watch.getUserId(), AutoPaymentStore.ACTIVE)
            .isPresent()) {
      return false;
    }
    autoPaymentRepository.saveAndFlush(
        AutoPayment.ofWatch(watch, event.searchId(), event.versionNo(), now));
    watch.buying(now);
    log.info("price watch {} met the target: search={}", watch.getId(), event.searchId());
    return true;
  }

  /**
   * 넘긴 자동 결제가 끝난 결과를 같은 트랜잭션에 적는다. 결제를 시작하기 전에 이번 회차에만 맞지 않은 것이면 다음 회차를 기다리고, 아니면 끝낸다. 결제를 시작한 뒤에는
   * 어떤 결과든 끝낸다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void settle(AutoPayment payment) {
    if (payment.getPriceWatchId() == null) {
      return;
    }
    PriceWatch watch = repository.findByIdForUpdate(payment.getPriceWatchId()).orElseThrow();
    Instant now = clock.instant();
    switch (payment.getStatus()) {
      case COMPLETED -> watch.completed(now);
      case CANCELLED -> watch.cancel(Objects.requireNonNull(payment.getReason()), now);
      case FAILED -> watch.fail(Objects.requireNonNull(payment.getReason()), now);
      case SKIPPED -> {
        AutoPaymentReason reason = Objects.requireNonNull(payment.getReason());
        if (PriceWatchPolicy.waitsForNextRound(reason)) {
          watch.waitForNextRound(now);
        } else {
          watch.fail(reason, now);
        }
      }
      case PREPARING, SCHEDULED, PAYING ->
          throw new IllegalArgumentException("auto payment is not finished: " + payment.getId());
    }
    log.info(
        "price watch {} after auto payment {}: {} {}",
        watch.getId(),
        payment.getId(),
        watch.getStatus(),
        payment.getReason());
  }

  private void announceEnded(PriceWatch watch) {
    events.publishEvent(
        new PriceWatchEndedEvent(
            watch.getUserId(), watch.getSourceSearchId(), watch.getDestination() + " 조건부 자동 결제"));
  }

  private static void stop(PriceWatch watch, AutoPaymentReason reason, Instant now) {
    watch.cancel(reason, now);
    log.info("price watch {} cancelled: {}", watch.getId(), reason);
  }
}
