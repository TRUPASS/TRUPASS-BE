package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.repository.CheckoutRepository;
import com.trupass.core.domain.ops.service.OpsIssue;
import com.trupass.core.domain.ops.service.OpsIssue.Level;
import com.trupass.core.domain.ops.service.OpsIssueSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/** 운영자가 봐야 하는 주문. 자동으로 되돌리지 못해 멈춘 주문과, 오래 끝나지 않는 주문이다. */
@Component
class CheckoutOpsIssues implements OpsIssueSource {

  /** 진행 중인 주문이 이만큼 그대로면 멈춘 것으로 본다. 정상이면 몇 분 안에 끝난다. */
  static final Duration STUCK_AFTER = Duration.ofHours(1);

  private final CheckoutRepository repository;
  private final Clock clock;

  CheckoutOpsIssues(CheckoutRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  @Override
  public Stream<OpsIssue> open() {
    Instant stuckBefore = clock.instant().minus(STUCK_AFTER);
    Limit limit = Limit.of(PAGE_SIZE);
    return Stream.concat(
        OpsIssueSource.readAll(
                after ->
                    repository.findByStatusAndIdGreaterThanOrderById(
                        CheckoutStatus.NEEDS_MANUAL_REVIEW, after, limit),
                Checkout::getId)
            .map(c ->
                OpsIssue.of(
                    Level.MONEY,
                    "checkout-review",
                    c.getId(),
                    c.getUpdatedAt(),
                    "주문 확인 필요: " + c.orderNo() + " (" + c.getFailureCode() + ")")),
        OpsIssueSource.readAll(
                after ->
                    repository.findByStatusInAndUpdatedAtBeforeAndIdGreaterThanOrderById(
                        CheckoutStore.RUNNING, stuckBefore, after, limit),
                Checkout::getId)
            .map(c ->
                OpsIssue.of(
                    Level.MONEY,
                    "checkout-stuck",
                    c.getId(),
                    c.getUpdatedAt(),
                    "주문이 1시간 넘게 끝나지 않음: " + c.orderNo() + " (" + c.getStatus() + ")")));
  }
}
