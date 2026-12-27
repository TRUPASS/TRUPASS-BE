package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.user.service.UserService;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 탈퇴한 회원의 주문에 남은 여행자 여권 정보를 지운다.
 *
 * <p>끝난 주문의 것은 탈퇴할 때 바로 지운다({@link CheckoutService#onUserWithdrawn}). 예약하거나 되돌리는 중이던 주문은 판매자에게 여권
 * 정보를 넘겨야 해서 남겨 두므로, 주문이 끝난 뒤에 여기서 지운다. 주문을 끝낼 때 지우면 탈퇴와 겹친 순간에 둘 다 상대가 지울 것으로 보고 넘어갈 수 있어, 커밋된 상태만
 * 보고 다시 찾는다.
 *
 * <p>서버가 뜨고 {@code trupass.checkout.withdrawn-passport-purge-initial-delay}(기본 1분) 뒤에 처음 돌고, {@code
 * trupass.checkout.withdrawn-passport-purge-interval}(기본 10분)마다 돈다. 조건으로만 지우므로 여러 인스턴스가 함께 돌아도 결과가
 * 같다.
 */
@Component
class WithdrawnPassportCleaner {
  private static final Logger log = LoggerFactory.getLogger(WithdrawnPassportCleaner.class);

  /** 한 트랜잭션에서 보는 탈퇴한 회원 수. */
  static final int BATCH = 200;

  private final UserService userService;
  private final CheckoutStore store;

  WithdrawnPassportCleaner(UserService userService, CheckoutStore store) {
    this.userService = userService;
    this.store = store;
  }

  // 서버가 자주 다시 떠도 정리가 돌게, 처음 도는 시각은 주기와 따로 짧게 둔다.
  @Scheduled(
      initialDelayString = "${trupass.checkout.withdrawn-passport-purge-initial-delay:1m}",
      fixedRateString = "${trupass.checkout.withdrawn-passport-purge-interval:10m}")
  void purge() {
    int cleared = 0;
    List<Long> withdrawn = userService.withdrawnUserIds(0, BATCH);
    while (!withdrawn.isEmpty()) {
      cleared += store.clearPassports(withdrawn);
      withdrawn = userService.withdrawnUserIds(withdrawn.getLast(), BATCH);
    }
    if (cleared > 0) {
      log.info("passports of withdrawn users cleared: {}", cleared);
    }
  }
}
