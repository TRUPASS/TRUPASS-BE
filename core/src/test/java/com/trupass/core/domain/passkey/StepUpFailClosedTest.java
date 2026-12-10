package com.trupass.core.domain.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.support.StepUpTestSupport;
import com.trupass.core.support.StepUpTestSupport.Session;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Redis에 닿지 않을 때(포트 1)의 재확인. 로그인과 조회는 그대로 되지만(fail-open), 재확인 토큰 · challenge · 최근 로그인 표식을 읽고 쓰지 못하는
 * 민감 동작은 통과시키지 않고 {@code PASSKEY503_1}로 닫는다(fail-closed).
 */
@SpringBootTest(properties = "spring.data.redis.port=1")
@AutoConfigureMockMvc
@Testcontainers
@Import(StepUpTestSupport.class)
class StepUpFailClosedTest {
  /** 형식은 맞는 재확인 토큰. Redis를 읽는 데까지 가게 한다. */
  private static final String WELL_FORMED_TOKEN = "a".repeat(43);

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:0.8.7-pg18")
              .asCompatibleSubstituteFor("postgres"));

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired StepUpTestSupport stepUp;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @Test
  void Redis가_죽으면_재확인_토큰을_확인할_수_없으므로_민감_동작을_거절한다() throws Exception {
    Session session = stepUp.verifiedLogin("fail-closed-token");
    stepUp.seedPasskey(session.userId());
    String customerKey = paymentMethodService.customerKey(session.userId());

    expectUnavailable(
        mockMvc.perform(
            delete("/users/me")
                .header("Authorization", session.bearer())
                .header(StepUpTestSupport.HEADER, WELL_FORMED_TOKEN)));
    expectUnavailable(
        mockMvc.perform(
            post("/payment-methods")
                .header("Authorization", session.bearer())
                .header(StepUpTestSupport.HEADER, WELL_FORMED_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"authKey\":\"bln_fail_closed\",\"customerKey\":\"" + customerKey + "\"}")));
    expectUnavailable(
        mockMvc.perform(
            delete("/payment-methods/{id}", 1)
                .header("Authorization", session.bearer())
                .header(StepUpTestSupport.HEADER, WELL_FORMED_TOKEN)));
    expectUnavailable(
        mockMvc.perform(
            delete("/passkeys/{id}", 1)
                .header("Authorization", session.bearer())
                .header(StepUpTestSupport.HEADER, WELL_FORMED_TOKEN)));
    expectUnavailable(stepUp.registrationOptions(session, WELL_FORMED_TOKEN));

    // 아무 것도 실행되지 않았다
    mockMvc
        .perform(get("/users/me").header("Authorization", session.bearer()))
        .andExpect(status().isOk());
    assertThat(count("payment_methods", session.userId())).isZero();
    assertThat(count("passkey_credentials", session.userId())).isEqualTo(1);
  }

  @Test
  void Redis가_죽으면_재확인을_시작할_수도_끝낼_수도_없다() throws Exception {
    Session session = stepUp.verifiedLogin("fail-closed-challenge");
    stepUp.seedPasskey(session.userId());

    expectUnavailable(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    expectUnavailable(
        stepUp.stepUpVerify(
            session,
            "{\"id\":\"Y3JlZA\",\"rawId\":\"Y3JlZA\",\"type\":\"public-key\",\"response\":"
                + "{\"clientDataJSON\":\"eyJ0eXBlIjoid2ViYXV0aG4uZ2V0IiwiY2hhbGxlbmdlIjoiQVFJRCIsIm9yaWdpbiI6Imh0dHA6Ly9sb2NhbGhvc3Q6NTE3MyJ9\",\"authenticatorData\":\"AAAA\",\"signature\":\"AAAA\"}}"));

    // 헤더가 없을 때의 안내는 Redis 없이도 그대로다
    mockMvc
        .perform(delete("/users/me").header("Authorization", session.bearer()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PASSKEY403_2"));
  }

  @Test
  void Redis가_죽으면_최근_로그인을_확인할_수_없으므로_패스키가_없는_사용자의_탈퇴와_첫_등록을_거절한다() throws Exception {
    Session session = stepUp.verifiedLogin("fail-closed-gate");

    expectUnavailable(
        mockMvc.perform(delete("/users/me").header("Authorization", session.bearer())));
    expectUnavailable(stepUp.registrationOptions(session, null));

    mockMvc
        .perform(get("/users/me").header("Authorization", session.bearer()))
        .andExpect(status().isOk());
    mockMvc
        .perform(get("/passkeys").header("Authorization", session.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.passkeys").isEmpty());
  }

  private static void expectUnavailable(ResultActions result) throws Exception {
    result
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.isSuccess").value(false))
        .andExpect(jsonPath("$.code").value("PASSKEY503_1"));
  }

  private int count(String table, Long userId) {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from " + table + " where user_id = ?", Integer.class, userId);
    return count == null ? 0 : count;
  }
}
