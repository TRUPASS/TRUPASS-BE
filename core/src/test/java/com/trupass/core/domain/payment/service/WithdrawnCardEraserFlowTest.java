package com.trupass.core.domain.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.domain.user.exception.UserErrorCode;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 탈퇴한 회원의 카드 지우기. 실제 DB와 Mock PG를 쓴다. 주기는 돌지 않게 하고 직접 부른다. */
@SpringBootTest(
    properties = {
      "trupass.checkout.resume-enabled=false",
      "trupass.payment.withdrawn-card-erase-interval=1h"
    })
@Testcontainers
@Import(ClockOverride.class)
class WithdrawnCardEraserFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired WithdrawnCardEraser eraser;
  @Autowired WithdrawnCardStore store;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired UserService userService;
  @Autowired MutableClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate transaction;
  @Autowired DataSource dataSource;

  @MockitoSpyBean PaymentClient paymentClient;

  private long userId;
  private long cardId;

  @BeforeEach
  void setUp() {
    clock.set(ClockOverride.T0);
    // 앞 테스트가 남긴 지울 카드가 섞이지 않게 비운다.
    jdbc.update("DELETE FROM checkouts");
    jdbc.update("DELETE FROM payment_methods");
    userId = newUser();
    cardId = newCard(userId);
  }

  @Test
  void 탈퇴하면_결제사에서_토큰을_폐기하고_카드_정보를_비운다() {
    long other = newUser();
    long othersCard = newCard(other);
    userService.withdraw(userId);
    // 탈퇴는 결제사를 기다리지 않는다.
    verify(paymentClient, never()).revokeBillingKey(any());

    eraser.eraseDue();

    verify(paymentClient, times(1))
        .revokeBillingKey(
            argThat(request ->
                request.billingKey().startsWith("mock_bk_")
                    && request.customerKey().equals(customerKey(userId))));
    assertErased(cardId);
    assertKept(othersCard);

    clock.advance(Duration.ofDays(1));
    eraser.eraseDue();
    verify(paymentClient, times(1)).revokeBillingKey(any());
  }

  @Test
  void 탈퇴하지_않은_회원의_카드는_건드리지_않는다() {
    eraser.eraseDue();

    verify(paymentClient, never()).revokeBillingKey(any());
    assertKept(cardId);
  }

  @Test
  void 결제사가_실패하면_남겨_두고_간격을_늘려_성공할_때까지_다시_한다() {
    doThrow(new GeneralException(PaymentErrorCode.PG_UNAVAILABLE))
        .when(paymentClient)
        .revokeBillingKey(any());
    userService.withdraw(userId);

    eraser.eraseDue();
    assertKept(cardId);
    eraser.eraseDue();
    verify(paymentClient, times(1)).revokeBillingKey(any());

    clock.advance(Duration.ofMinutes(1));
    eraser.eraseDue();
    verify(paymentClient, times(2)).revokeBillingKey(any());
    clock.advance(Duration.ofMinutes(1));
    eraser.eraseDue();
    verify(paymentClient, times(2)).revokeBillingKey(any());

    // 준비한 간격을 다 써도 마지막 간격으로 계속한다.
    for (int i = 0; i < 6; i++) {
      clock.advance(Duration.ofHours(6));
      eraser.eraseDue();
    }
    verify(paymentClient, times(8)).revokeBillingKey(any());
    assertKept(cardId);

    doCallRealMethod().when(paymentClient).revokeBillingKey(any());
    clock.advance(Duration.ofHours(6));
    eraser.eraseDue();
    assertErased(cardId);
  }

  @Test
  void 한_장이_실패해도_나머지는_지운다() {
    long second = newCard(userId);
    doThrow(new IllegalStateException("예상하지 못한 오류"))
        .doCallRealMethod()
        .when(paymentClient)
        .revokeBillingKey(any());
    userService.withdraw(userId);

    eraser.eraseDue();

    assertKept(cardId);
    assertErased(second);
  }

  @Test
  void 예약하거나_되돌리는_중인_주문이_쓰는_카드는_주문이_끝난_뒤에_지운다() {
    for (String running : List.of("IN_PROGRESS", "COMPENSATING")) {
      long user = newUser();
      long card = newCard(user);
      long checkoutId = newCheckout(user, card, running);
      userService.withdraw(user);

      eraser.eraseDue();
      assertKept(card);

      jdbc.update("UPDATE checkouts SET status = 'COMPLETED' WHERE id = ?", checkoutId);
      clock.advance(WithdrawnCardStore.IN_USE_WAIT);
      eraser.eraseDue();
      assertErased(card);
    }
  }

  @Test
  void 취소하는_중이거나_확인이_필요한_주문은_카드를_쓰지_않으므로_기다리지_않는다() {
    for (String status : List.of("CANCELLING", "NEEDS_MANUAL_REVIEW", "DRAFT")) {
      long user = newUser();
      long card = newCard(user);
      newCheckout(user, card, status);
      userService.withdraw(user);

      eraser.eraseDue();

      assertErased(card);
    }
  }

  @Test
  void 탈퇴_전에_삭제한_카드는_결제사를_부르지_않고_남은_정보만_비운다() {
    paymentMethodService.delete(userId, cardId);
    Object deletedAt = row(cardId).get("deleted_at");
    clearInvocations(paymentClient);
    userService.withdraw(userId);
    clock.advance(Duration.ofMinutes(1));

    eraser.eraseDue();

    verify(paymentClient, never()).revokeBillingKey(any());
    assertErased(cardId);
    assertThat(row(cardId).get("deleted_at")).isEqualTo(deletedAt);
  }

  @Test
  void 탈퇴와_겹쳐_뒤늦게_저장된_카드도_지운다() {
    userService.withdraw(userId);
    eraser.eraseDue();
    long late = newCard(userId);

    eraser.eraseDue();

    assertErased(late);
  }

  @Test
  void 탈퇴한_회원에게는_고객_키를_새로_만들지_않는다() {
    long user = newUser();
    userService.withdraw(user);

    assertThatThrownBy(() -> paymentMethodService.customerKey(user))
        .hasMessage(UserErrorCode.WITHDRAWN_USER.getMessage());

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM payment_customers WHERE user_id = ?", Integer.class, user))
        .isZero();
  }

  @Test
  void 고객_키를_만드는_중이면_탈퇴가_기다렸다가_그_고객까지_표시한다() throws Exception {
    long user = newUser();
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<?> withdrawal =
          transaction.execute(status -> {
            paymentMethodService.customerKey(user);
            Future<?> started = executor.submit(() -> userService.withdraw(user));
            assertThatThrownBy(() -> started.get(500, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            return started;
          });
      withdrawal.get(10, TimeUnit.SECONDS);
    }

    assertThat(
            jdbc.queryForObject(
                "SELECT withdrawn_at IS NOT NULL FROM payment_customers WHERE user_id = ?",
                Boolean.class,
                user))
        .isTrue();
  }

  @Test
  void 한_서버가_맡은_카드는_맡은_시간이_지나기_전에_다른_서버가_집지_않는다() {
    userService.withdraw(userId);

    WithdrawnCardStore.Claim first = store.claim(cardId).orElseThrow();
    assertThat(store.claim(cardId)).isEmpty();

    // 맡은 서버가 꺼졌다. 다른 서버가 이어받은 뒤에는 앞 서버의 실패 기록이 다음 시각을 바꾸지 않는다.
    clock.advance(WithdrawnCardStore.LEASE);
    assertThat(store.claim(cardId)).isPresent();
    Object nextAt = row(cardId).get("erase_next_at");
    store.retryLater(first);
    assertThat(row(cardId).get("erase_next_at")).isEqualTo(nextAt);
  }

  @Test
  void 이_기능_전에_탈퇴한_회원의_카드도_지울_대상이_된다() {
    String schema = "before_v31";
    flyway(schema, "30").migrate();
    long withdrawn = oldUser(schema, true);
    long active = oldUser(schema, false);

    flyway(schema, "31").migrate();

    assertThat(
            jdbc.queryForList(
                "SELECT user_id FROM "
                    + schema
                    + ".payment_customers WHERE withdrawn_at IS NOT NULL",
                Long.class))
        .containsExactly(withdrawn)
        .doesNotContain(active);
  }

  // ---------------------------------------------------------------- 도우미

  private void assertErased(long paymentMethodId) {
    Map<String, Object> row = row(paymentMethodId);
    assertThat(row.get("status")).isEqualTo("DELETED");
    assertThat(row.get("deleted_at")).isNotNull();
    assertThat(row.get("erased_at")).isNotNull();
    for (String column :
        List.of("billing_key", "card_company", "card_last4", "expiry_month", "expiry_year")) {
      assertThat(row.get(column)).as(column).isNull();
    }
  }

  private void assertKept(long paymentMethodId) {
    Map<String, Object> row = row(paymentMethodId);
    assertThat(row.get("status")).isEqualTo("ACTIVE");
    assertThat(row.get("billing_key")).isNotNull();
    assertThat(row.get("card_last4")).isNotNull();
    assertThat(row.get("erased_at")).isNull();
  }

  private Map<String, Object> row(long paymentMethodId) {
    return jdbc.queryForMap("SELECT * FROM payment_methods WHERE id = ?", paymentMethodId);
  }

  private String customerKey(long user) {
    return jdbc.queryForObject(
        "SELECT customer_key FROM payment_customers WHERE user_id = ?", String.class, user);
  }

  private long newUser() {
    return insertUser("users", false);
  }

  private long insertUser(String table, boolean withdrawn) {
    String sub = "erase-" + UUID.randomUUID();
    Timestamp now = Timestamp.from(ClockOverride.T0);
    return jdbc.queryForObject(
        "INSERT INTO "
            + table
            + " (google_sub, email, name, created_at, updated_at, last_login_at, withdrawn_at)"
            + " VALUES (?, ?, '카드', ?, ?, ?, ?) RETURNING id",
        Long.class,
        sub,
        sub + "@example.com",
        now,
        now,
        now,
        withdrawn ? now : null);
  }

  private long newCard(long user) {
    return paymentMethodService
        .register(
            user,
            new PaymentMethodReqDTO.Register(
                "bln_" + UUID.randomUUID(), paymentMethodService.customerKey(user)))
        .paymentMethodId();
  }

  private long newCheckout(long user, long card, String status) {
    Timestamp now = Timestamp.from(ClockOverride.T0);
    return jdbc.queryForObject(
        """
        INSERT INTO checkouts (public_id, user_id, payment_method_id, order_name, total_amount, currency,
            status, payment_provider, created_at, updated_at)
        VALUES (?, ?, ?, '주문', 1000, 'KRW', ?, 'mock', ?, ?) RETURNING id
        """,
        Long.class,
        "co_" + UUID.randomUUID().toString().replace("-", ""),
        user,
        card,
        status,
        now,
        now);
  }

  private Flyway flyway(String schema, String target) {
    return Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .schemas(schema)
        .target(target)
        .load();
  }

  private long oldUser(String schema, boolean withdrawn) {
    long id = insertUser(schema + ".users", withdrawn);
    jdbc.update(
        "INSERT INTO "
            + schema
            + ".payment_customers (user_id, customer_key, created_at) VALUES (?, ?, now())",
        id,
        "tp_cus_old_" + id);
    return id;
  }
}
