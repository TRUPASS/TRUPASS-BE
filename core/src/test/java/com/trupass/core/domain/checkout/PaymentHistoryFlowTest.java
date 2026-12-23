package com.trupass.core.domain.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.support.BookedTripTestSupport;
import com.trupass.core.support.ClockOverride;
import com.trupass.core.support.MutableClock;
import com.trupass.core.support.StepUpTestSupport;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 결제 내역. 주문과 원장은 행을 직접 넣는다(결제해서 생기는 흐름은 {@code CheckoutApiFlowTest}가 본다). */
@SpringBootTest(properties = "trupass.checkout.resume-enabled=false")
@AutoConfigureMockMvc
@Testcontainers
@Import({StepUpTestSupport.class, ClockOverride.class, BookedTripTestSupport.class})
class PaymentHistoryFlowTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired StepUpTestSupport stepUp;
  @Autowired MutableClock clock;
  @Autowired BookedTripTestSupport bookings;

  @MockitoBean GoogleAuthClient googleAuthClient;

  private String sub;
  private StepUpTestSupport.Session session;

  @BeforeEach
  void setUp() throws Exception {
    clock.set(ClockOverride.T0);
    sub = "payments-" + UUID.randomUUID();
    session = stepUp.verifiedLogin(sub);
  }

  @Test
  void 결제한_적이_없으면_빈_목록이다() throws Exception {
    list("")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.items.length()").value(0))
        .andExpect(jsonPath("$.result.nextBefore").isEmpty());
  }

  @Test
  void 주문_상태와_원장으로_결제_상태와_환불_금액을_준다() throws Exception {
    long paid = order("COMPLETED", null, 500_000, 0);
    long reversed = order("COMPENSATED", null, 500_000, 500_000);
    long cancelling = order("CANCELLING", null, 500_000, 0);
    long full = order("CANCELLED", null, 500_000, 500_000);
    long fee = order("CANCELLED", null, 500_000, 470_000);
    long outside = order("NEEDS_MANUAL_REVIEW", "CHECKOUT409_6", 500_000, 100_000);
    long unknown = order("NEEDS_MANUAL_REVIEW", "PAYMENT504_1", 0, 0);
    // 결제하기 전에 끝났거나 아직 승인하지 않은 주문
    for (String status : List.of("COMPENSATED", "DRAFT")) {
      jdbc.update(
          "UPDATE checkout_steps SET external_id = NULL WHERE step_type = 'COLLECT' AND checkout_id = ?",
          order(status, null, 0, 0));
    }

    String body = list("").andReturn().getResponse().getContentAsString();

    assertThat(JsonPath.<List<Integer>>read(body, "$.result.items[*].checkoutId"))
        .containsExactly(
            (int) unknown,
            (int) outside,
            (int) fee,
            (int) full,
            (int) cancelling,
            (int) reversed,
            (int) paid);
    assertThat(JsonPath.<List<String>>read(body, "$.result.items[*].status"))
        .containsExactly(
            "UNDER_REVIEW",
            "UNDER_REVIEW",
            "PARTIALLY_REFUNDED",
            "REFUNDED",
            "REFUNDING",
            "REFUNDED",
            "PAID");
    assertThat(JsonPath.<List<Integer>>read(body, "$.result.items[*].refundedAmount"))
        .containsExactly(0, 100_000, 470_000, 500_000, 0, 500_000, 0);
    assertThat(JsonPath.<List<Integer>>read(body, "$.result.items[*].tripId"))
        .as("예약이 끝난 적 없는 주문은 내 여행에 없다")
        .containsExactly(
            null, (int) outside, (int) fee, (int) full, (int) cancelling, null, (int) paid);
    list("")
        .andExpect(jsonPath("$.result.items[0].amount").value(500_000))
        .andExpect(jsonPath("$.result.items[0].paidAt").isEmpty())
        .andExpect(jsonPath("$.result.items[2].refundedAt").value("2026-12-01T01:00:00Z"))
        .andExpect(jsonPath("$.result.items[6].paidAt").value("2026-11-30T15:00:00Z"))
        .andExpect(jsonPath("$.result.items[6].cardCompany").value("목업카드"))
        .andExpect(jsonPath("$.result.items[6].cardLast4").value("1234"))
        .andExpect(jsonPath("$.result.items[6].orderNo").value("TP-20261130-%04d".formatted(paid)));
  }

  @Test
  void 나눠_읽고_남의_결제는_나오지_않는다() throws Exception {
    long first = order("COMPLETED", null, 500_000, 0);
    long second = order("COMPLETED", null, 500_000, 0);
    long third = order("COMPLETED", null, 500_000, 0);

    list("?size=2")
        .andExpect(jsonPath("$.result.items.length()").value(2))
        .andExpect(jsonPath("$.result.items[0].checkoutId").value(third))
        .andExpect(jsonPath("$.result.nextBefore").value(second));
    list("?size=2&before=" + second)
        .andExpect(jsonPath("$.result.items.length()").value(1))
        .andExpect(jsonPath("$.result.items[0].checkoutId").value(first))
        .andExpect(jsonPath("$.result.nextBefore").isEmpty());
    for (String wrong : List.of("?size=0", "?size=51", "?before=0")) {
      list(wrong)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("COMMON400_1"));
    }
    session = stepUp.verifiedLogin("payments-other-" + UUID.randomUUID());
    list("").andExpect(jsonPath("$.result.items.length()").value(0));
  }

  private long order(String status, String failureCode, long paid, long refunded) {
    long id = bookings.trip(session.userId(), status, failureCode, "2026-12-18", 2);
    ledger(id, "CUSTOMER_PAYMENT", paid, "2026-11-30T15:00:00Z");
    ledger(id, "CUSTOMER_REFUND", refunded, "2026-12-01T01:00:00Z");
    return id;
  }

  private void ledger(long checkoutId, String type, long amount, String at) {
    if (amount == 0) {
      return;
    }
    jdbc.update(
        """
        INSERT INTO ledger_entries (entry_key, checkout_id, entry_type, debit_account,
            credit_account, merchant_id, amount, currency, occurred_at)
        VALUES (?, ?, ?, 'A', 'B', 'trupass', ?, 'KRW', ?::timestamptz)
        """,
        UUID.randomUUID().toString(),
        checkoutId,
        type,
        amount,
        at);
  }

  private ResultActions list(String query) throws Exception {
    return mockMvc.perform(get("/payments" + query).header("Authorization", session.bearer()));
  }
}
