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
import com.trupass.core.global.config.PasskeyRelyingParty;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 패스키 설정(RP ID)이 빠진 채 뜬 서버. 기동과 로그인 · 조회는 그대로 되고, 패스키 API와 민감 동작(탈퇴 · 결제수단 변경)만 {@code
 * PASSKEY503_2}로 닫힌다. 운영 환경 변수를 넣지 않고 배포했을 때의 모습이다.
 */
@SpringBootTest(properties = "trupass.passkey.rp-id=")
@AutoConfigureMockMvc
@Testcontainers
@Import(StepUpTestSupport.class)
class PasskeyNotConfiguredTest {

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
  @Autowired PasskeyRelyingParty relyingParty;
  @Autowired PaymentMethodService paymentMethodService;
  @Autowired StepUpTestSupport stepUp;

  @MockitoBean GoogleAuthClient googleAuthClient;

  @Test
  void 설정이_없어도_서버는_뜨고_로그인과_조회는_된다() throws Exception {
    assertThat(relyingParty.isConfigured()).isFalse();

    Session session = stepUp.verifiedLogin("not-configured-read");

    mockMvc
        .perform(get("/users/me").header("Authorization", session.bearer()))
        .andExpect(status().isOk());
    mockMvc
        .perform(get("/passkeys").header("Authorization", session.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result.passkeys").isEmpty());
    mockMvc
        .perform(get("/payment-methods").header("Authorization", session.bearer()))
        .andExpect(status().isOk());
  }

  @Test
  void 설정이_없으면_민감_동작은_재확인_토큰이_있어도_닫힌다() throws Exception {
    Session session = stepUp.verifiedLogin("not-configured-sensitive");
    String customerKey = paymentMethodService.customerKey(session.userId());
    String card = "{\"authKey\":\"bln_not_configured\",\"customerKey\":\"" + customerKey + "\"}";

    // 헤더가 없을 때: 패스키 등록 안내(PASSKEY403_1)가 아니라 설정 문제로 답한다
    expectNotConfigured(
        mockMvc.perform(delete("/users/me").header("Authorization", session.bearer())));
    expectNotConfigured(
        mockMvc.perform(
            post("/payment-methods")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(card)));
    expectNotConfigured(
        mockMvc.perform(
            delete("/payment-methods/{id}", 1).header("Authorization", session.bearer())));

    // 설정이 빠지기 전에 받아 둔 토큰이 있어도 마찬가지다
    expectNotConfigured(
        mockMvc.perform(
            delete("/users/me")
                .header("Authorization", session.bearer())
                .header(
                    StepUpTestSupport.HEADER,
                    stepUp.tokenFor(session, StepUpAction.USER_WITHDRAW, null))));
    expectNotConfigured(
        mockMvc.perform(
            post("/payment-methods")
                .header("Authorization", session.bearer())
                .header(
                    StepUpTestSupport.HEADER,
                    stepUp.tokenFor(session, StepUpAction.PAYMENT_METHOD_REGISTER, null))
                .contentType(MediaType.APPLICATION_JSON)
                .content(card)));

    // 본문 검증은 그보다 먼저다
    mockMvc
        .perform(
            post("/payment-methods")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"authKey\":\"\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON400_1"));

    mockMvc
        .perform(get("/users/me").header("Authorization", session.bearer()))
        .andExpect(status().isOk());
    assertThat(
            jdbc.queryForObject(
                "select count(*) from payment_methods where user_id = ?",
                Integer.class,
                session.userId()))
        .isZero();
  }

  @Test
  void 설정이_없으면_패스키_등록과_재확인_API가_닫힌다() throws Exception {
    Session session = stepUp.verifiedLogin("not-configured-passkey");

    expectNotConfigured(stepUp.registrationOptions(session, null));
    expectNotConfigured(stepUp.registrationVerify(session, "{}"));
    expectNotConfigured(stepUp.stepUpOptions(session, StepUpAction.USER_WITHDRAW, null));
    expectNotConfigured(stepUp.stepUpVerify(session, "{}"));
    expectNotConfigured(
        mockMvc.perform(delete("/passkeys/{id}", 1).header("Authorization", session.bearer())));

    assertThat(
            jdbc.queryForObject(
                "select count(*) from passkey_credentials where user_id = ?",
                Integer.class,
                session.userId()))
        .isZero();
  }

  private static void expectNotConfigured(ResultActions result) throws Exception {
    result
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.isSuccess").value(false))
        .andExpect(jsonPath("$.code").value("PASSKEY503_2"));
  }
}
