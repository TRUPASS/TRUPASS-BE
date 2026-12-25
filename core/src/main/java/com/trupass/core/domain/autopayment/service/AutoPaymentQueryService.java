package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.dto.AutoPaymentResDTO;
import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * 자동 결제 상태를 읽는다.
 *
 * <p>트랜잭션을 열지 않는다. {@link #blocked}가 다른 서비스의 거절을 받아 값으로 바꾸는데, 트랜잭션 안에서 받으면 그 트랜잭션이 되돌려진다.
 */
@Service
public class AutoPaymentQueryService {
  private final AutoPaymentStore store;
  private final AutoPaymentPolicy policy;
  private final AutoPaymentReservationService reservationService;
  private final SearchQueryService searchQueryService;
  private final Clock clock;

  AutoPaymentQueryService(
      AutoPaymentStore store,
      AutoPaymentPolicy policy,
      AutoPaymentReservationService reservationService,
      SearchQueryService searchQueryService,
      Clock clock) {
    this.store = store;
    this.policy = policy;
    this.reservationService = reservationService;
    this.searchQueryService = searchQueryService;
    this.clock = clock;
  }

  /**
   * 그 검색 버전의 자동 결제. 켜지 않은 검색이면 비어 있다.
   *
   * @throws GeneralException 내 검색이 아니면 {@code SEARCH404_1}, 없는 버전이면 {@code SEARCH404_2}
   */
  public AutoPaymentResDTO.AutoPaymentState state(Long userId, Long searchId, int versionNo) {
    searchQueryService.requireVersion(userId, searchId, versionNo);
    return new AutoPaymentResDTO.AutoPaymentState(
        clock.instant(),
        store.find(searchId, versionNo).map(AutoPaymentResDTO.AutoPaymentInfo::of).orElse(null));
  }

  /** 지금 켤 수 있는지와 기다리는 자동 결제. */
  public AutoPaymentResDTO.MyAutoPayment mine(Long userId) {
    // 한 번만 읽는다. 따로 읽으면 그사이 끝난 것 때문에 "기다리는 것이 있다"면서 pending이 비어 있을 수 있다.
    Optional<AutoPayment> pending = store.active(userId);
    return new AutoPaymentResDTO.MyAutoPayment(
        clock.instant(),
        policy.openFor(userId),
        blocked(userId, pending),
        pending.map(AutoPaymentResDTO.AutoPaymentInfo::of).orElse(null));
  }

  private AutoPaymentResDTO.@Nullable AutoPaymentBlock blocked(
      Long userId, Optional<AutoPayment> pending) {
    try {
      reservationService.requireReady(userId, pending);
      return null;
    } catch (GeneralException e) {
      return AutoPaymentResDTO.AutoPaymentBlock.of(e.getErrorCode());
    }
  }
}
