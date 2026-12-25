package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.checkout.service.FakeMerchant.Fault;
import com.trupass.core.domain.checkout.service.FakeMerchant.Op;
import com.trupass.core.domain.document.exception.DocumentErrorCode;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.ClockOverride;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 3분 뒤 결제와 결과 메일: 예정 시각이 되면 한 번만 결제하고, 막히면 까닭과 돈이 어떻게 됐는지 남기고, 다시 결제하지 않는다. */
@SpringBootTest(
    properties = {
      // 서버가 다시 떴을 때 주문을 이어 가는 작업. 짧은 주기로 돌려 재시작을 흉내 낸다.
      "trupass.checkout.resume-interval=200ms",
      "trupass.auto-payment.enabled=true",
      "trupass.auto-payment.check-interval=1h",
      "trupass.auto-payment.result-mail-interval=1h",
      "trupass.auto-payment.mail-retry-interval=20ms",
      "trupass.documents.mail.send-interval=1h",
      "trupass.documents.app-url=https://trupass.test",
    })
@AutoConfigureMockMvc
@Testcontainers
class AutoPaymentPayFlowTest extends AutoPaymentFlowSupport {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired AutoPaymentPayer payer;
  @Autowired AutoPaymentStore store;
  @Autowired AutoPaymentResultMailer resultMailer;
  @Autowired AutoPaymentOpsIssues opsIssues;
  @Autowired PlatformTransactionManager transactionManager;

  @MockitoSpyBean PaymentClient paymentClient;
  @MockitoSpyBean AutoPaymentPolicy policy;
  @MockitoSpyBean CheckoutTripService checkoutTripService;

  /** 앞 테스트가 남긴 메일을 이 테스트가 보내지 않게 한다. */
  @BeforeEach
  void noMailsLeft() {
    jdbc.update(
        "UPDATE auto_payments SET result_mail_status = 'SENT' WHERE result_mail_status = 'PENDING'");
  }

  // ---------------------------------------------------------------- 결제

  @Test
  void 메일을_보내고_3분이_되면_등록된_카드로_결제하고_예약을_확정한다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    long checkoutId = checkoutId(searchId);

    clock.advance(Duration.ofSeconds(179));
    payer.payDue();
    state(searchId).andExpect(jsonPath("$.result.autoPayment.status").value("SCHEDULED"));
    progress(checkoutId).andExpect(jsonPath("$.result.autoPaid").value(false));

    clock.advance(Duration.ofSeconds(1));
    payer.payDue();
    awaitStatus(searchId, "COMPLETED");
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.reason").value(nullValue()))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("PAID"))
        .andExpect(jsonPath("$.result.autoPayment.checkoutId").value(checkoutId))
        .andExpect(jsonPath("$.result.autoPayment.cancellable").value(false));
    progress(checkoutId)
        .andExpect(jsonPath("$.result.status").value("COMPLETED"))
        .andExpect(jsonPath("$.result.autoPaid").value(true))
        .andExpect(jsonPath("$.result.approvedAt").value("2026-12-01T00:03:00Z"));
    assertPaidOnce(checkoutId);

    // 확정 메일은 지금 있는 대기열이 보낸다. 결제하지 못했다는 메일은 없다.
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM document_mails WHERE checkout_id = ? AND reason = 'CONFIRMED'",
                Integer.class,
                checkoutId))
        .isEqualTo(1);
    resultMailer.sendDue();
    assertThat(mails).hasSize(1);
    assertThat(notifications()).containsExactly("BOOKING_CONFIRMED");

    // 끝났으므로 다음 검색에 다시 켤 수 있다.
    mine().andExpect(jsonPath("$.result.blocked").value(nullValue()));
  }

  @Test
  void 여러_서버가_동시에_집어도_한_번만_결제한다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    clock.advance(Duration.ofMinutes(3));
    var due = store.due();
    assertThat(due).hasSize(1);

    together(8, i -> payer.pay(due.getFirst()));

    awaitStatus(searchId, "COMPLETED");
    assertPaidOnce(checkoutId(searchId));
    assertThat(merchant.calls().stream().filter(c -> c.startsWith("CONFIRM"))).hasSize(2);
  }

  @Test
  void 멈추기와_결제가_겹치면_먼저_처리된_쪽만_남는다() throws Exception {
    for (int round = 0; round < 6; round++) {
      setUp();
      autoMandate();
      long searchId = scheduled();
      long checkoutId = checkoutId(searchId);
      long id = autoPaymentId(searchId);
      clock.advance(Duration.ofMinutes(3));
      var payment =
          store.due().stream().filter(a -> a.getId().equals(id)).findFirst().orElseThrow();
      AtomicInteger cancelStatus = new AtomicInteger();

      together(
          2,
          i -> {
            if (i == 0) {
              payer.pay(payment);
            } else {
              cancelStatus.set(cancel(id).andReturn().getResponse().getStatus());
            }
          });

      if (cancelStatus.get() == 200) {
        assertThat(checkoutStatus(checkoutId)).isEqualTo(CheckoutStatus.DRAFT.name());
        state(searchId)
            .andExpect(jsonPath("$.result.autoPayment.status").value("CANCELLED"))
            .andExpect(jsonPath("$.result.autoPayment.charge").value("NONE"));
      } else {
        assertThat(cancelStatus.get()).isEqualTo(409);
        awaitStatus(searchId, "COMPLETED");
        assertPaidOnce(checkoutId);
      }
    }
  }

  @Test
  void 멈춘_뒤에는_예정_시각이_지나도_결제하지_않는다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    clock.advance(Duration.ofMinutes(3));
    var payment = store.due().getFirst();
    cancel(payment.getId()).andExpect(status().isOk());

    payer.pay(payment); // 멈추기 전에 읽어 둔 것으로 결제하려 한다.
    payer.payDue();

    state(searchId).andExpect(jsonPath("$.result.autoPayment.reason").value("USER"));
    assertNothingPaid(searchId);
    resultMailer.sendDue();
    assertThat(mails).as("사용자가 멈춘 것은 메일로 알리지 않는다").hasSize(1);
    assertThat(notifications()).isEmpty();
  }

  // ---------------------------------------------------------------- 서버 재시작

  @Test
  void 서버가_꺼졌다_켜져도_저장된_예정_시각을_보고_이어_가고_견적이_만료됐으면_결제하지_않는다() throws Exception {
    autoMandate();
    long late = scheduled();
    clock.advance(Duration.ofMinutes(9));
    payer.payDue();
    awaitStatus(late, "COMPLETED");
    assertPaidOnce(checkoutId(late));

    setUp();
    autoMandate();
    long expired = scheduled();
    clock.advance(Duration.ofMinutes(10));
    payer.payDue();
    assertNotPaid(expired, "QUOTE_EXPIRED");
    // 초안이 이미 지워졌어도 같다.
    setUp();
    autoMandate();
    long deleted = scheduled();
    jdbc.update("DELETE FROM checkouts WHERE id = ?", checkoutId(deleted));
    clock.advance(Duration.ofDays(2));
    payer.payDue();
    clock.set(ClockOverride.T0); // 로그인 토큰이 만료되지 않은 때로 돌려 읽는다.
    state(deleted).andExpect(jsonPath("$.result.autoPayment.reason").value("QUOTE_EXPIRED"));
  }

  @Test
  void 승인을_적은_직후_서버가_꺼졌으면_주문_엔진이_이어_가고_다시_승인하지_않는다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    long checkoutId = checkoutId(searchId);
    clock.advance(Duration.ofMinutes(3));
    // 승인과 PAYING은 한 트랜잭션에 적힌다. 커밋된 뒤 예약 · 결제를 시작하기 전에 꺼진 상태를 만든다.
    jdbc.update(
        """
        WITH approved AS (
          UPDATE checkouts SET status = 'IN_PROGRESS', auto_approved = true,
              approved_at = TIMESTAMPTZ '2026-12-01T00:03:00Z' WHERE id = ? RETURNING id)
        UPDATE auto_payments SET status = 'PAYING', charge = 'PENDING'
        WHERE checkout_id = (SELECT id FROM approved)
        """,
        checkoutId);

    payer.payDue();
    awaitStatus(searchId, "COMPLETED");
    payer.payDue();
    assertPaidOnce(checkoutId);
  }

  @Test
  void 결제한_뒤_예약하다_꺼졌으면_같은_결제로_이어_간다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    merchant.beforeNext(
        Op.PAY,
        "B",
        () -> {
          // 실행 스레드가 결과를 적지 못하고 죽는다. 주문은 맡은 시간이 끝날 때까지 그대로 남는다.
          throw new Error("server stopped");
        });
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitCall("PAY B");
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.status").value("PAYING"))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("PENDING"))
        .andExpect(jsonPath("$.result.autoPayment.cancellable").value(false));
    cancel(autoPaymentId(searchId))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("AUTOPAY409_2"));

    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitStatus(searchId, "COMPLETED");
    assertPaidOnce(checkoutId(searchId));
  }

  // ---------------------------------------------------------------- 결제 직전 확인

  @Test
  void 그사이_권한을_폐기했거나_한도를_다_썼으면_결제하지_않는다() throws Exception {
    long mandateId = autoMandate();
    long revoked = scheduled();
    revoke(mandateId);
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    assertNotPaid(revoked, "MANDATE_UNAVAILABLE");

    setUp();
    mandateId = autoMandate();
    long used = scheduled();
    jdbc.update("UPDATE mandates SET monthly_limit = 100000 WHERE id = ?", mandateId);
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    assertNotPaid(used, "OVER_MONTHLY_LIMIT");
  }

  @Test
  void 그사이_같은_날짜의_여행이_확정됐거나_다른_주문을_결제하는_중이면_결제하지_않는다() throws Exception {
    autoMandate();
    long conflict = scheduled();
    bookedTrips.trip(userId, "COMPLETED", null, "2026-12-20", 2);
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    assertNotPaid(conflict, "DATE_CONFLICT");

    setUp();
    autoMandate();
    long running = scheduled();
    runningTrip("2027-03-01");
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    assertNotPaid(running, "OTHER_PAYMENT_RUNNING");
  }

  @Test
  void 결제하던_같은_날짜의_주문이_날짜를_확인한_직후_확정돼도_결제하지_않는다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    long other = runningTrip("2026-12-20");
    willAnswer(
            call -> {
              Object overlaps = call.callRealMethod();
              CompletableFuture.runAsync(() ->
                      jdbc.update("UPDATE checkouts SET status = 'COMPLETED' WHERE id = ?", other))
                  .join();
              return overlaps;
            })
        .given(checkoutTripService)
        .overlapsBooked(anyLong(), anyLong());
    clock.advance(Duration.ofMinutes(3));

    payer.payDue();

    assertNotPaid(searchId, "OTHER_PAYMENT_RUNNING");
    verify(paymentClient, never()).approveWithBillingKey(any());
  }

  @Test
  void 잠금을_기다리는_사이_견적이_만료되면_결제하지_않는다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    clock.advance(Duration.ofMinutes(10).minusSeconds(1));
    var payment = store.due().getFirst();

    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<?> paying =
          new TransactionTemplate(transactionManager)
              .execute(tx -> {
                jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", userId);
                Future<?> started = pool.submit(() -> payer.pay(payment));
                awaitLockWaiter();
                clock.advance(Duration.ofSeconds(2));
                return started;
              });
      paying.get();
    }

    assertNotPaid(searchId, "QUOTE_EXPIRED");
  }

  @Test
  void 기능을_끄면_예정_시각이_된_것도_결제하지_않는다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    clock.advance(Duration.ofMinutes(3));
    willReturn(false).given(policy).openFor(anyLong());
    payer.payDue();
    assertSkipped(searchId, "FEATURE_OFF");
    assertNothingPaid(searchId);
  }

  // ---------------------------------------------------------------- 결제 · 예약 실패

  @Test
  void 카드가_거절되면_예약하지_않고_다시_결제하지_않는다() throws Exception {
    autoMandate();
    // Mock PG는 999,999원을 거절한다.
    merchant.quotePrice("A", 799_999);
    long searchId = scheduled();
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitStatus(searchId, "FAILED");
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.reason").value("CARD_DECLINED"))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("NONE"));
    assertThat(merchant.calls()).contains("RELEASE A", "RELEASE B").doesNotContain("PAY A");

    clock.advance(Duration.ofMinutes(1));
    payer.payDue();
    watcher.watch();
    verify(paymentClient, times(1)).approveWithBillingKey(any());

    resultMailer.sendDue();
    assertThat(mails.getLast().text())
        .contains("카드 결제가 승인되지 않았습니다.", "카드에서 돈이 빠지지 않았습니다.")
        .contains("https://trupass.test/results?searchId=" + searchId + "&versionNo=1");
    assertThat(notifications()).as("결제를 시작한 뒤의 결과는 주문 알림이 알린다").containsExactly("BOOKING_FAILED");
  }

  @Test
  void 예약하지_못하면_모두_환불하고_그렇게_알린다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    merchant.fail(Op.CONFIRM, "B", Fault.BEFORE, MerchantErrorCode.TIMEOUT, 2);
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitStatus(searchId, "FAILED");
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.reason").value("BOOKING_FAILED"))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("REFUNDED"));

    resultMailer.sendDue();
    assertThat(mails.getLast().text()).contains("항공이나 숙소를 예약하지 못했습니다.", "결제한 금액은 모두 환불했습니다.");
  }

  @Test
  void 되돌리지도_못하면_운영자가_확인한다고_알린다() throws Exception {
    autoMandate();
    long searchId = scheduled();
    merchant.fail(Op.CONFIRM, "B", Fault.BEFORE, MerchantErrorCode.REJECTED, 1);
    clock.advance(Duration.ofMinutes(3));
    payer.payDue();
    awaitStatus(searchId, "FAILED");
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.reason").value("UNDER_REVIEW"))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("UNDER_REVIEW"));

    resultMailer.sendDue();
    assertThat(mails.getLast().text())
        .contains("운영자가 확인하고 있습니다", "다시 결제하지 마세요")
        .contains("https://trupass.test/pay/processing?checkoutId=" + checkoutId(searchId))
        .doesNotContain("직접 결제하기");
  }

  // ---------------------------------------------------------------- 결과 메일

  @Test
  void 결제하지_않고_끝나면_메일과_화면_알림으로_한_번_알린다() throws Exception {
    autoMandate();
    merchant.fail(Op.QUOTE, "A", Fault.BEFORE, MerchantErrorCode.OFFER_NOT_FOUND, 1);
    long searchId = startAndFinish(2);
    assertSkipped(searchId, "QUOTE_FAILED");

    resultMailer.sendDue();
    resultMailer.sendDue();
    assertThat(mails).hasSize(1);
    assertThat(mails.getFirst().text())
        .contains("항공사나 숙소에서 확정 금액을 받지 못했습니다.", "카드에서 돈이 빠지지 않았습니다.")
        .doesNotContain("확정 금액:", "홍길동", "M12345678");
    mockMvc
        .perform(get("/notifications").header("Authorization", session.bearer()))
        .andExpect(jsonPath("$.result.items.length()").value(1))
        .andExpect(jsonPath("$.result.items[0].type").value("AUTO_PAYMENT_NOT_PAID"))
        .andExpect(jsonPath("$.result.items[0].subject").value("AI 자동 결제"))
        .andExpect(jsonPath("$.result.items[0].checkoutId").value(nullValue()))
        .andExpect(jsonPath("$.result.items[0].searchId").value(searchId));
  }

  @Test
  void 결과_메일이_나가지_않으면_간격을_늘려_다시_보내고_끝내_안_되면_운영자에게_알린다() throws Exception {
    autoMandate();
    merchant.fail(Op.QUOTE, "A", Fault.BEFORE, MerchantErrorCode.OFFER_NOT_FOUND, 1);
    long searchId = startAndFinish(2);
    assertSkipped(searchId, "QUOTE_FAILED");
    AtomicInteger tries = new AtomicInteger();
    willAnswer(
            call -> {
              tries.incrementAndGet();
              throw new GeneralException(DocumentErrorCode.MAIL_UNAVAILABLE);
            })
        .given(mailClient)
        .send(any());

    resultMailer.sendDue();
    resultMailer.sendDue();
    assertThat(tries).as("1분이 지나야 다시 보낸다").hasValue(1);
    for (Duration wait : AutoPaymentMailStore.BACKOFF) {
      clock.advance(wait);
      resultMailer.sendDue();
    }
    assertThat(tries).hasValue(5);
    clock.advance(Duration.ofDays(1));
    resultMailer.sendDue();
    assertThat(tries).as("포기했다").hasValue(5);
    assertThat(opsIssues.open())
        .anyMatch(
            issue -> issue.text().contains("자동 결제 " + autoPaymentId(searchId) + " (QUOTE_FAILED"));
  }

  @Test
  void 실제로_보내지_않는_메일_설정이면_결과_메일을_보낸_것으로_치지_않고_남겨_둔다() throws Exception {
    autoMandate();
    merchant.fail(Op.QUOTE, "A", Fault.BEFORE, MerchantErrorCode.OFFER_NOT_FOUND, 1);
    assertSkipped(startAndFinish(2), "QUOTE_FAILED");
    willReturn(false).given(policy).mailReady();
    resultMailer.sendDue();
    assertThat(mails).isEmpty();

    willReturn(true).given(policy).mailReady();
    resultMailer.sendDue();
    assertThat(mails).hasSize(1);
  }

  @Test
  void 거절된_결과_메일은_다시_보내지_않는다() throws Exception {
    autoMandate();
    merchant.fail(Op.QUOTE, "A", Fault.BEFORE, MerchantErrorCode.OFFER_NOT_FOUND, 1);
    assertSkipped(startAndFinish(2), "QUOTE_FAILED");
    willThrow(new GeneralException(DocumentErrorCode.MAIL_REJECTED)).given(mailClient).send(any());
    resultMailer.sendDue();
    clock.advance(Duration.ofDays(1));
    resultMailer.sendDue();
    verify(mailClient, times(1)).send(any());
  }

  // ---------------------------------------------------------------- 도우미

  @FunctionalInterface
  private interface Task {
    void run(int index) throws Exception;
  }

  /** 여러 스레드가 한꺼번에 시작하게 한다. */
  private static void together(int count, Task task) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<?>> running = new ArrayList<>();
      for (int i = 0; i < count; i++) {
        int index = i;
        running.add(
            pool.submit(() -> {
              start.await();
              task.run(index);
              return null;
            }));
      }
      start.countDown();
      for (Future<?> one : running) {
        one.get();
      }
    }
  }

  /** 다른 실행자가 진행을 맡고 있는 주문. */
  private long runningTrip(String startDate) {
    long checkoutId = bookedTrips.trip(userId, "COMPLETED", null, startDate, 2);
    jdbc.update(
        "UPDATE checkouts SET status = 'IN_PROGRESS', lease_until = TIMESTAMPTZ '2026-12-02T00:00:00Z',"
            + " lease_owner = 'other' WHERE id = ?",
        checkoutId);
    return checkoutId;
  }

  /** 이 DB에서 잠금을 기다리는 연결이 생길 때까지 기다린다. */
  private void awaitLockWaiter() {
    for (int i = 0; i < 100; i++) {
      if (jdbc.queryForObject(
              "SELECT count(*) FROM pg_stat_activity"
                  + " WHERE datname = current_database() AND wait_event_type = 'Lock'",
              Integer.class)
          > 0) {
        return;
      }
      LockSupport.parkNanos(Duration.ofMillis(50).toNanos());
    }
    throw new AssertionError("nobody waits for the lock");
  }

  private void awaitCall(String call) throws InterruptedException {
    for (int i = 0; i < 100 && !merchant.calls().contains(call); i++) {
      Thread.sleep(50);
    }
    assertThat(merchant.calls()).contains(call);
  }

  private long checkoutId(long searchId) {
    return jdbc.queryForObject(
        "SELECT checkout_id FROM auto_payments WHERE search_id = ?", Long.class, searchId);
  }

  private String checkoutStatus(long checkoutId) {
    return jdbc.queryForObject(
        "SELECT status FROM checkouts WHERE id = ?", String.class, checkoutId);
  }

  private List<String> notifications() {
    return jdbc.queryForList(
        "SELECT notification_type FROM notifications WHERE user_id = ? ORDER BY id",
        String.class,
        userId);
  }

  private ResultActions progress(long checkoutId) throws Exception {
    return mockMvc.perform(
        get("/checkouts/" + checkoutId).header("Authorization", session.bearer()));
  }

  private void assertPaidOnce(long checkoutId) {
    assertThat(checkoutStatus(checkoutId)).isEqualTo("COMPLETED");
    assertThat(
            jdbc.queryForList(
                "SELECT amount FROM ledger_entries WHERE checkout_id = ?"
                    + " AND entry_type = 'CUSTOMER_PAYMENT'",
                Long.class,
                checkoutId))
        .containsExactly(500_000L);
    String publicId =
        jdbc.queryForObject(
            "SELECT public_id FROM checkouts WHERE id = ?", String.class, checkoutId);
    verify(paymentClient, times(1))
        .approveWithBillingKey(
            argThat(request -> request != null && request.checkoutId().equals(publicId)));
  }

  private void assertNothingPaid(long searchId) {
    assertThat(checkoutStatus(checkoutId(searchId))).isEqualTo(CheckoutStatus.DRAFT.name());
    verify(paymentClient, never()).approveWithBillingKey(any());
  }

  /** 결제를 시작하지 않고 끝났고, 다시 돌려도 그대로이며, 화면 알림이 남았다. */
  private void assertNotPaid(long searchId, String reason) throws Exception {
    payer.payDue();
    state(searchId)
        .andExpect(jsonPath("$.result.autoPayment.status").value("FAILED"))
        .andExpect(jsonPath("$.result.autoPayment.reason").value(reason))
        .andExpect(jsonPath("$.result.autoPayment.charge").value("NONE"));
    assertThat(checkoutStatus(checkoutId(searchId))).isEqualTo(CheckoutStatus.DRAFT.name());
    assertThat(notifications()).containsExactly("AUTO_PAYMENT_NOT_PAID");
  }
}
