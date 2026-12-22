package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.payment.service.PaymentChargeService;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 진행 중인데 아무도 맡고 있지 않은 주문을 이어 간다. 서버가 주문 도중에 꺼지면 맡은 시간({@code trupass.checkout.lease})이 지난 뒤 여기서 다시
 * 맡는다. 서버가 뜰 때 한 번, 그 뒤 {@code trupass.checkout.resume-interval}(기본 30초)마다 본다.
 *
 * <p>같은 주문을 여러 실행자가 동시에 집어도 {@link CheckoutStore#claim}이 하나만 통과시킨다. {@code
 * trupass.checkout.resume-enabled=false}면 띄우지 않는다(테스트).
 */
@Component
@ConditionalOnProperty(name = "trupass.checkout.resume-enabled", matchIfMissing = true)
class CheckoutResumer {
  private static final Logger log = LoggerFactory.getLogger(CheckoutResumer.class);

  private final CheckoutStore store;
  private final CheckoutRunner runner;
  private final PaymentChargeService paymentChargeService;
  private final Clock clock;

  CheckoutResumer(
      CheckoutStore store,
      CheckoutRunner runner,
      PaymentChargeService paymentChargeService,
      Clock clock) {
    this.store = store;
    this.runner = runner;
    this.paymentChargeService = paymentChargeService;
    this.clock = clock;
  }

  @EventListener(ApplicationReadyEvent.class)
  void onStartup() {
    resume();
  }

  @Scheduled(
      fixedDelayString = "${trupass.checkout.resume-interval:30s}",
      initialDelayString = "${trupass.checkout.resume-interval:30s}")
  void resume() {
    long stranded = store.runningOnOtherProvider();
    if (stranded > 0) {
      // 결제 결과는 결제한 결제사만 안다. 다른 결제사로 이어 가면 승인된 결제를 두고 되돌림 완료로 닫을 수 있다. 설정을 되돌리면 이어 간다.
      log.error("checkouts not resumed: paid with another payment client, pending={}", stranded);
    }
    List<Long> ids = store.resumable(clock.instant());
    if (ids.isEmpty()) {
      return;
    }
    if (!paymentChargeService.supportsCancel()) {
      // Mock PG로 시작한 주문을 결제 취소를 못 하는 결제사 설정에서 이어 가면 되돌리기가 멈춘다. 설정을 되돌릴 때까지 손대지 않는다.
      log.error("checkouts not resumed: payment client cannot cancel, pending={}", ids.size());
      return;
    }
    log.info("resuming {} checkouts", ids.size());
    for (Long id : ids) {
      runner.run(id);
    }
  }
}
