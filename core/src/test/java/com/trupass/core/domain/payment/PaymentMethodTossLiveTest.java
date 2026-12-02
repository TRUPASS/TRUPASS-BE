package com.trupass.core.domain.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.toss.TossPaymentClient;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import com.trupass.core.global.common.crypto.AesGcmCipher;
import com.trupass.core.support.StepUpTestSupport;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 토스 테스트 상점에 실제로 붙어 우리 API(POST · DELETE /payment-methods)로 빌링키 발급과 삭제를 확인하는 수동 테스트. CI에서는 환경 변수가
 * 없어서 건너뛴다. 테스트 키라 돈은 빠지지 않는다. 실행 방법은 {@code tools/toss-billing-test/README.md}를 본다.
 *
 * <p>{@link com.trupass.core.domain.payment.client.toss.TossBillingLiveTest}는 토스 클라이언트만 확인하고, 이
 * 테스트는 고객 키 확인 · 암호화 저장 · 삭제 상태까지 서버 흐름 전체를 확인한다.
 *
 * <p>authKey는 한 번만 쓸 수 있어서 {@code TossBillingLiveTest}와 환경 변수 이름을 나눴다. 한 번의 빌드에서 두 테스트가 같은 authKey로
 * 함께 돌지 않는다.
 *
 * <ul>
 *   <li>{@code TOSS_SECRET_KEY}: API 개별 연동 테스트 시크릿 키(test_sk_)
 *   <li>{@code TOSS_LIVE_API_AUTH_KEY}: 카드 등록창이 돌려준 authKey(한 번만 쓸 수 있다)
 *   <li>{@code TOSS_LIVE_API_CUSTOMER_KEY}: 카드 등록창을 열 때 쓴 customerKey
 * </ul>
 */
@EnabledIfEnvironmentVariable(named = "TOSS_LIVE_API_AUTH_KEY", matches = ".+")
@SpringBootTest(properties = "trupass.clients.payment=toss")
@AutoConfigureMockMvc
@Testcontainers
@Import(StepUpTestSupport.class)
class PaymentMethodTossLiveTest {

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
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired AesGcmCipher cipher;
  @Autowired PaymentClient paymentClient;
  @Autowired StepUpTestSupport stepUp;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @Test
  void 우리_API로_토스_빌링키를_발급받아_등록하고_삭제한다() throws Exception {
    assertThat(paymentClient).isInstanceOf(TossPaymentClient.class);
    String customerKey = System.getenv("TOSS_LIVE_API_CUSTOMER_KEY");

    String login = login("sub-toss-live");
    Number userIdValue = JsonPath.read(login, "$.result.user.userId");
    long userId = userIdValue.longValue();
    String accessToken = JsonPath.read(login, "$.result.tokens.accessToken");
    // 서버는 고객 키를 무작위로 만든다. 테스트 페이지에서 카드를 등록할 때 쓴 키를 이 사용자의 고객 키로 맞춘다.
    jdbcTemplate.update(
        "INSERT INTO payment_customers (user_id, customer_key, created_at) VALUES (?, ?, ?)",
        userId,
        customerKey,
        java.sql.Timestamp.from(Instant.now()));

    String registered =
        mockMvc
            .perform(
                post("/payment-methods")
                    .header("Authorization", "Bearer " + accessToken)
                    // 패스키로 재확인한 것으로 친다
                    .header(
                        StepUpTestSupport.HEADER,
                        stepUp.tokenFor(accessToken, StepUpAction.PAYMENT_METHOD_REGISTER, null))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"authKey\":\""
                            + System.getenv("TOSS_LIVE_API_AUTH_KEY")
                            + "\",\"customerKey\":\""
                            + customerKey
                            + "\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.code").value("COMMON201"))
            .andExpect(jsonPath("$.result.billingKey").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Number idValue = JsonPath.read(registered, "$.result.paymentMethodId");
    long paymentMethodId = idValue.longValue();
    System.out.printf(
        "[toss-live] registered: paymentMethodId=%d cardCompany=%s cardType=%s cardLast4=%s%n",
        paymentMethodId,
        JsonPath.<String>read(registered, "$.result.cardCompany"),
        JsonPath.<String>read(registered, "$.result.cardType"),
        JsonPath.<String>read(registered, "$.result.cardLast4"));

    // DB에는 암호문만 있다. 빌링키는 찍지 않는다.
    String stored =
        jdbcTemplate.queryForObject(
            "SELECT billing_key FROM payment_methods WHERE id = ?", String.class, paymentMethodId);
    assertThat(stored).startsWith("v1:");
    String billingKey = cipher.decrypt(stored);
    assertThat(stored).doesNotContain(billingKey);
    System.out.println("[toss-live] stored billing key is encrypted OK");

    mockMvc
        .perform(
            delete("/payment-methods/{id}", paymentMethodId)
                .header("Authorization", "Bearer " + accessToken)
                .header(
                    StepUpTestSupport.HEADER,
                    stepUp.tokenFor(
                        accessToken,
                        StepUpAction.PAYMENT_METHOD_DELETE,
                        String.valueOf(paymentMethodId))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("COMMON200"));
    mockMvc
        .perform(get("/payment-methods").header("Authorization", "Bearer " + accessToken))
        .andExpect(jsonPath("$.result.paymentMethods").isEmpty());
    System.out.println("[toss-live] deleted via API OK");

    // 토스에서도 지워졌는지: 그 빌링키로 결제하면 거절된다.
    String orderId = "tp-live-" + UUID.randomUUID().toString().substring(0, 8);
    assertThatThrownBy(() ->
            paymentClient.approveWithBillingKey(
                new PaymentClientReqDTO.ApproveWithBillingKey(
                    billingKey,
                    customerKey,
                    orderId,
                    "삭제 후 결제",
                    Money.krw(1_000),
                    new IdempotencyKey(orderId))))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(PaymentErrorCode.PAYMENT_REJECTED);
    System.out.println("[toss-live] charge after delete rejected by toss OK");

    mockMvc
        .perform(
            delete("/payment-methods/{id}", paymentMethodId)
                .header("Authorization", "Bearer " + accessToken)
                .header(
                    StepUpTestSupport.HEADER,
                    stepUp.tokenFor(
                        accessToken,
                        StepUpAction.PAYMENT_METHOD_DELETE,
                        String.valueOf(paymentMethodId))))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("PAYMENT404_2"));
    System.out.println("[toss-live] delete again 404 OK");
  }

  private String login(String sub) throws Exception {
    given(googleAuthClient.verifyIdToken(sub))
        .willReturn(
            new GoogleAuthClientResDTO.IdToken(sub, sub + "@example.com", true, "여행자", null));
    return mockMvc
        .perform(
            post("/auth/google")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"idToken\":\"" + sub + "\"}"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }
}
