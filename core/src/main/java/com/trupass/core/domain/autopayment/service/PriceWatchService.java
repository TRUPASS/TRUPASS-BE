package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.dto.PriceWatchResDTO;
import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import org.springframework.stereotype.Service;

/** 조건부 자동 결제를 보고 멈춘다. 거는 것은 {@link PriceWatchRegisterService}가 한다. */
@Service
public class PriceWatchService {
  private static final int MAX_CANCEL_TRIES = 3;

  private final PriceWatchStore store;
  private final AutoPaymentStore autoPayments;
  private final Clock clock;

  PriceWatchService(PriceWatchStore store, AutoPaymentStore autoPayments, Clock clock) {
    this.store = store;
    this.autoPayments = autoPayments;
    this.clock = clock;
  }

  public PriceWatchResDTO.PriceWatchList list(Long userId) {
    return new PriceWatchResDTO.PriceWatchList(
        clock.instant(),
        store.list(userId).stream().map(PriceWatchResDTO.PriceWatchInfo::of).toList());
  }

  /**
   * 멈춘다. 자동 결제로 넘긴 뒤면 자동 결제를 멈추고, 그러면 예약도 같은 트랜잭션에서 끝난다. 이미 끝났으면 바꾸지 않고 그대로 준다. 기능을 꺼도 멈출 수 있다.
   *
   * @throws GeneralException 내 것이 아니면 {@code AUTOPAY404_3}, 결제를 시작했으면 {@code AUTOPAY409_2}
   */
  public PriceWatchResDTO.PriceWatchInfo cancel(Long userId, Long priceWatchId) {
    PriceWatch watch = store.cancelByUser(userId, priceWatchId);
    // 멈추는 사이 이번 회차가 끝나 WATCHING으로 돌아가면 다시 멈춘다. 다음 회차는 몇 시간 뒤라 되풀이되지 않는다.
    for (int i = 0; i < MAX_CANCEL_TRIES && watch.getStatus() == PriceWatchStatus.BUYING; i++) {
      store
          .handedOver(watch)
          .ifPresent(payment -> autoPayments.cancelByUser(userId, payment.getId()));
      watch = store.cancelByUser(userId, priceWatchId);
    }
    return PriceWatchResDTO.PriceWatchInfo.of(watch);
  }
}
