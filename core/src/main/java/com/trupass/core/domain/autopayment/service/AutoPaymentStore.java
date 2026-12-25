package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentStatus;
import com.trupass.core.domain.autopayment.event.AutoPaymentReadyEvent;
import com.trupass.core.domain.autopayment.repository.AutoPaymentRepository;
import com.trupass.core.domain.search.event.SearchFinishedEvent;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 자동 결제를 저장하고 상태를 바꾼다. 짧은 트랜잭션만 열고 외부 호출은 하지 않는다. 상태를 바꾸는 메서드는 행을 잠그고 지금 상태를 다시 본다. */
@Component
class AutoPaymentStore {
  private static final Logger log = LoggerFactory.getLogger(AutoPaymentStore.class);

  /** 기다리거나 결제하는 중. 한 사람에 하나뿐이다(DB 부분 유니크 인덱스). */
  static final Set<AutoPaymentStatus> ACTIVE =
      EnumSet.of(
          AutoPaymentStatus.PREPARING, AutoPaymentStatus.SCHEDULED, AutoPaymentStatus.PAYING);

  private static final Set<AutoPaymentStatus> WAITING =
      EnumSet.of(AutoPaymentStatus.PREPARING, AutoPaymentStatus.SCHEDULED);

  private final AutoPaymentRepository repository;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  AutoPaymentStore(
      AutoPaymentRepository repository, ApplicationEventPublisher events, Clock clock) {
    this.repository = repository;
    this.events = events;
    this.clock = clock;
  }

  /** 검색을 시작하는 트랜잭션에 함께 적는다. 회원 행은 부르는 쪽이 이미 잠갔다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public AutoPayment reserve(Long userId, Long searchId, int versionNo, List<Long> travelerIds) {
    return repository.save(
        new AutoPayment(userId, searchId, versionNo, travelerIds, clock.instant()));
  }

  @Transactional(readOnly = true)
  public Optional<AutoPayment> active(Long userId) {
    return repository.findByUserIdAndStatusIn(userId, ACTIVE);
  }

  @Transactional(readOnly = true)
  public Optional<AutoPayment> find(Long searchId, int versionNo) {
    return repository.findBySearchIdAndSearchVersionNo(searchId, versionNo);
  }

  /** 견적을 받을 차례인 자동 결제. 그사이 끝났으면 비어 있다. */
  @Transactional(readOnly = true)
  public Optional<AutoPayment> preparing(Long autoPaymentId) {
    return repository
        .findById(autoPaymentId)
        .filter(a -> a.getStatus() == AutoPaymentStatus.PREPARING);
  }

  /** 아직 결제를 시작하지 않은 자동 결제 전부. 회원마다 하나뿐이고 몇 분이면 끝나 많지 않다. */
  @Transactional(readOnly = true)
  public List<AutoPayment> waiting() {
    return repository.findByStatusInOrderById(WAITING);
  }

  /** 검색 결과를 적는 트랜잭션에 함께 적는다. 끝났으면 메일 기한을 정하고, 실패했거나 취소했으면 결제하지 않고 끝낸다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onSearchFinished(SearchFinishedEvent event) {
    AutoPayment payment =
        repository
            .findBySearchForUpdate(event.searchId(), event.versionNo())
            .filter(a -> a.getStatus() == AutoPaymentStatus.PREPARING)
            .orElse(null);
    if (payment == null) {
      return;
    }
    Instant now = clock.instant();
    switch (event.status()) {
      case COMPLETED -> {
        payment.searchCompleted(now.plus(AutoPaymentPolicy.NOTICE_LIMIT), now);
        events.publishEvent(new AutoPaymentReadyEvent(payment.getId()));
      }
      case CANCELED -> payment.cancel(AutoPaymentReason.SEARCH_CANCELED, now);
      case FAILED -> payment.skip(AutoPaymentReason.SEARCH_FAILED, now);
      case IN_PROGRESS -> throw new IllegalArgumentException("search is not finished: " + event);
    }
  }

  /** 견적을 적는다. 그사이 끝났으면 적지 않고 false를 돌려준다. */
  @Transactional
  public boolean quoted(Long autoPaymentId, AutoPayment.Quote quote) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (payment.getStatus() != AutoPaymentStatus.PREPARING) {
      return false;
    }
    payment.quoted(quote, clock.instant());
    return true;
  }

  /** 결제하지 않고 끝낸다. 이미 끝났거나 결제를 시작했으면 아무것도 하지 않는다. */
  @Transactional
  public boolean skip(Long autoPaymentId, AutoPaymentReason reason) {
    AutoPayment payment = repository.findByIdForUpdate(autoPaymentId).orElseThrow();
    if (!payment.getStatus().waiting()) {
      return false;
    }
    payment.skip(reason, clock.instant());
    log.info("auto payment {} skipped: {}", autoPaymentId, reason);
    return true;
  }
}
