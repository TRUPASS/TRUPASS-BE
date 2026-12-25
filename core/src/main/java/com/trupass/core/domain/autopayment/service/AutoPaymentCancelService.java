package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.dto.AutoPaymentResDTO;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import org.springframework.stereotype.Service;

/** 사용자가 자동 결제를 멈춘다. 결제를 시작하기 전까지만 멈출 수 있다. 기능을 꺼도 멈출 수 있다. */
@Service
public class AutoPaymentCancelService {
  private final AutoPaymentStore store;
  private final Clock clock;

  AutoPaymentCancelService(AutoPaymentStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  /**
   * 화면에서 멈춘다. 이미 멈췄거나 결제하지 않고 끝났으면 그대로 둔다.
   *
   * @throws GeneralException 내 것이 아니면 {@code AUTOPAY404_1}, 결제를 시작했으면 {@code AUTOPAY409_2}
   */
  public AutoPaymentResDTO.AutoPaymentState cancel(Long userId, Long autoPaymentId) {
    return new AutoPaymentResDTO.AutoPaymentState(
        clock.instant(),
        AutoPaymentResDTO.AutoPaymentInfo.of(store.cancelByUser(userId, autoPaymentId)));
  }

  /**
   * 메일 링크로 멈춘다. 로그인하지 않아도 된다. 링크를 받은 사람은 상태만 알 수 있다.
   *
   * @throws GeneralException 쓸 수 없는 토큰이면 {@code AUTOPAY404_2}, 결제를 시작했으면 {@code AUTOPAY409_2}
   */
  public AutoPaymentResDTO.CancelledByToken cancelByToken(String token) {
    return new AutoPaymentResDTO.CancelledByToken(
        store.cancelByToken(new CancelToken(token).hash()).getStatus());
  }
}
