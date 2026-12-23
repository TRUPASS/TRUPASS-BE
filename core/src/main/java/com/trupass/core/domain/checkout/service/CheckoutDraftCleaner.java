package com.trupass.core.domain.checkout.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 승인하지 않고 만료된 주문 초안을 지운다. 초안에는 여행자의 여권번호 · 생년월일 복사본이 있어, 쓰지 않는 초안을 계속 두지 않는다.
 *
 * <p>승인 기한({@code expiresAt})이 지나고 {@code trupass.checkout.draft-retention}(기본 24시간)이 더 지난 초안만 지운다.
 * 그 전에는 만료된 초안도 조회할 수 있고, 지운 뒤에는 없는 주문({@code CHECKOUT404_1})이다. 초안은 돈이 움직이지 않았고 판매자에게는 견적만 받았으므로
 * 취소하거나 정산할 것이 없다.
 *
 * <p>주기는 {@code trupass.checkout.draft-purge-interval}(기본 1시간)이다. 조건으로만 지우므로 여러 인스턴스가 함께 돌아도 결과가
 * 같다.
 */
@Component
class CheckoutDraftCleaner {
  private static final Logger log = LoggerFactory.getLogger(CheckoutDraftCleaner.class);

  /** 서버가 뜬 뒤 처음 돌기까지의 시간. 자주 다시 떠도 정리가 돌게 주기와 따로 짧게 둔다. */
  private static final String INITIAL_DELAY = "1m";

  /** 한 트랜잭션에서 지우는 수. */
  static final int BATCH = 200;

  /** 한 번에 도는 묶음 수. 나머지는 다음 주기에 지운다(다른 주기 작업과 스레드를 나눠 쓴다). */
  private static final int MAX_BATCHES = 50;

  private final CheckoutStore store;
  private final Clock clock;
  private final Duration retention;

  CheckoutDraftCleaner(
      CheckoutStore store,
      Clock clock,
      @Value("${trupass.checkout.draft-retention:24h}") Duration retention) {
    if (retention.isNegative()) {
      throw new IllegalArgumentException(
          "trupass.checkout.draft-retention must not be negative: " + retention);
    }
    this.store = store;
    this.clock = clock;
    this.retention = retention;
  }

  @Scheduled(
      initialDelayString = INITIAL_DELAY,
      fixedRateString = "${trupass.checkout.draft-purge-interval:1h}")
  void purge() {
    Instant before = clock.instant().minus(retention);
    int total = 0;
    for (int i = 0; i < MAX_BATCHES; i++) {
      int deleted = store.purgeDrafts(before, BATCH);
      total += deleted;
      if (deleted < BATCH) {
        break;
      }
    }
    if (total > 0) {
      log.info("expired checkout drafts deleted: {}", total);
    }
  }
}
