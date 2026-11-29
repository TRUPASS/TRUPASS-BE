package com.trupass.core.domain.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.auth.client.dto.GoogleAuthClientResDTO;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 결제수단 등록: 로그인 → 고객 키 → POST /payment-methods. Google 검증만 가짜로 바꾸고 실제 DB와 Mock PG를 쓴다. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class PaymentMethodFlowTest {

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
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired JdbcTemplate jdbcTemplate;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @Test
  void 카드를_등록하면_201로_카드_정보를_주고_billing_key는_암호화해서_저장한다() throws Exception {
    Login login = login("sub-card");
    String customerKey = paymentMethodService.customerKey(login.userId());

    register(login.accessToken(), "bln_card_1", customerKey)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.isSuccess").value(true))
        .andExpect(jsonPath("$.code").value("COMMON201"))
        .andExpect(jsonPath("$.result.paymentMethodId").isNumber())
        .andExpect(jsonPath("$.result.cardCompany").value("목업카드"))
        .andExpect(jsonPath("$.result.cardType").value("CREDIT"))
        .andExpect(jsonPath("$.result.cardLast4").isString())
        .andExpect(jsonPath("$.result.expiryMonth").value(12))
        .andExpect(jsonPath("$.result.status").value("ACTIVE"))
        .andExpect(jsonPath("$.result.linkedToMandate").value(false))
        .andExpect(jsonPath("$.result.createdAt").isString())
        .andExpect(jsonPath("$.result.billingKey").doesNotExist());

    String stored =
        jdbcTemplate.queryForObject(
            "SELECT billing_key FROM payment_methods WHERE user_id = ?",
            String.class,
            login.userId());
    assertThat(stored).startsWith("v1:").doesNotContain("mock_bk_");
  }

  @Test
  void 고객_키는_사용자마다_하나이고_다시_불러도_같다() throws Exception {
    Long userId = login("sub-customer").userId();

    String first = paymentMethodService.customerKey(userId);

    assertThat(first).startsWith("tp_cus_");
    assertThat(paymentMethodService.customerKey(userId)).isEqualTo(first);
  }

  @Test
  void 내_고객_키가_아니면_400() throws Exception {
    Login me = login("sub-me");
    Login other = login("sub-other");
    paymentMethodService.customerKey(me.userId());
    String othersKey = paymentMethodService.customerKey(other.userId());

    register(me.accessToken(), "bln_other", othersKey)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("PAYMENT400_1"));
  }

  @Test
  void 고객_키를_만들기_전이면_400() throws Exception {
    Login login = login("sub-no-customer");

    register(login.accessToken(), "bln_none", "tp_cus_guess")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("PAYMENT400_1"));
  }

  @Test
  void PG가_거절하면_422이고_저장하지_않는다() throws Exception {
    Login login = login("sub-reject");
    String customerKey = paymentMethodService.customerKey(login.userId());

    register(login.accessToken(), "fail_bln", customerKey)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PAYMENT422_3"));

    // 같은 authKey를 다시 보내도 거절한다(한 번만 쓸 수 있다)
    register(login.accessToken(), "bln_reuse", customerKey).andExpect(status().isCreated());
    register(login.accessToken(), "bln_reuse", customerKey)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PAYMENT422_3"));

    Integer count =
        jdbcTemplate.queryForObject(
            "SELECT count(*) FROM payment_methods WHERE user_id = ?",
            Integer.class,
            login.userId());
    assertThat(count).isEqualTo(1);
  }

  @Test
  void PG_서버_오류는_502_시간_초과는_504() throws Exception {
    Login login = login("sub-pg-down");
    String customerKey = paymentMethodService.customerKey(login.userId());

    register(login.accessToken(), "error_bln", customerKey)
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.code").value("PAYMENT502_1"));
    register(login.accessToken(), "timeout_bln", customerKey)
        .andExpect(status().isGatewayTimeout())
        .andExpect(jsonPath("$.code").value("PAYMENT504_1"));
  }

  @Test
  void 필수값이_없으면_400() throws Exception {
    Login login = login("sub-invalid");

    mockMvc
        .perform(
            post("/payment-methods")
                .header("Authorization", "Bearer " + login.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"authKey\":\"\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));
  }

  @Test
  void 토큰이_없으면_401() throws Exception {
    mockMvc
        .perform(
            post("/payment-methods")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"authKey\":\"bln\",\"customerKey\":\"tp_cus_x\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("COMMON401"));
  }

  private ResultActions register(String accessToken, String authKey, String customerKey)
      throws Exception {
    return mockMvc.perform(
        post("/payment-methods")
            .header("Authorization", "Bearer " + accessToken)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"authKey\":\"" + authKey + "\",\"customerKey\":\"" + customerKey + "\"}"));
  }

  private Login login(String sub) throws Exception {
    given(googleAuthClient.verifyIdToken(sub))
        .willReturn(
            new GoogleAuthClientResDTO.IdToken(sub, sub + "@example.com", true, "여행자", null));
    String body =
        mockMvc
            .perform(
                post("/auth/google")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"idToken\":\"" + sub + "\"}"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Number userId = JsonPath.read(body, "$.result.user.userId");
    return new Login(userId.longValue(), JsonPath.read(body, "$.result.tokens.accessToken"));
  }

  private record Login(Long userId, String accessToken) {}
}
