package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.autopayment.repository.PriceWatchRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

  private final PriceWatchRepository repository;
  private final Clock clock;

  PriceWatchStore(PriceWatchRepository repository, Clock clock) {
    this.repository = repository;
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

  /** 탈퇴하면 멈추고 여행자 번호를 지운다. 탈퇴 트랜잭션 안에서 부른다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void withdraw(Long userId) {
    repository
        .findByUserIdForUpdate(userId, ACTIVE)
        .filter(watch -> watch.getStatus() != PriceWatchStatus.BUYING)
        .ifPresent(watch -> stop(watch, AutoPaymentReason.WITHDRAWN, clock.instant()));
    repository.clearPersonal(userId);
  }

  private static void stop(PriceWatch watch, AutoPaymentReason reason, Instant now) {
    watch.cancel(reason, now);
    log.info("price watch {} cancelled: {}", watch.getId(), reason);
  }
}
