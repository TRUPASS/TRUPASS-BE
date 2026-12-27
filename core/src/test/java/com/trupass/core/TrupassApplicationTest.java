package com.trupass.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.trupass.core.domain.auth.client.GoogleAuthClient;
import com.trupass.core.domain.mandate.client.AuditClient;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.trip.client.AgentClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

// 판매자 구현체를 mock으로, 서버 주소를 아무도 받지 않는 포트로 둔다. 개발자가 mock-merchant를 띄워 두었거나
// TRUPASS_CLIENTS_MERCHANT · MOCK_MERCHANT_BASE_URL을 바꿨어도 연결 실패 테스트가 흔들리지 않는다.
@SpringBootTest(
    properties = {
      "trupass.clients.merchant=mock",
      "trupass.services.mock-merchant-base-url=http://127.0.0.1:1",
      // 테스트는 local 프로필로 떠서 키 없이 열린다. 운영처럼 키를 요구하게 한다.
      "trupass.services.internal-api-key-required=true",
      "trupass.services.agent-internal-api-key=" + TrupassApplicationTest.INTERNAL_KEY
    })
@AutoConfigureMockMvc
@Testcontainers
class TrupassApplicationTest {

  static final String INTERNAL_KEY = "test-internal-key";

  /** infra/docker-compose.yml과 같은 이미지를 쓴다. */
  static final String POSTGRES_IMAGE = "pgvector/pgvector:0.8.7-pg18";

  @Container @ServiceConnection
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer(
          DockerImageName.parse(POSTGRES_IMAGE).asCompatibleSubstituteFor("postgres"));

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine")).withExposedPorts(6379);

  @Autowired ApplicationContext context;

  @Autowired MockMvc mockMvc;

  @Test
  void 컨텍스트가_뜨고_client마다_구현체가_하나씩_연결된다() {
    assertThat(context.getBean(MerchantClient.class)).isNotNull();
    assertThat(context.getBean(PaymentClient.class)).isNotNull();
    assertThat(context.getBean(AuditClient.class)).isNotNull();
    assertThat(context.getBean(AgentClient.class)).isNotNull();
    assertThat(context.getBean(GoogleAuthClient.class)).isNotNull();
  }

  @Test
  void 헬스체크와_OpenAPI_문서가_열린다() throws Exception {
    mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
    mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
  }

  @Test
  void FE_개발_서버_origin에_CORS가_열려_있다() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs").header("Origin", "http://localhost:5173"))
        .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
  }

  @Test
  void 검증_실패는_공통_응답_형식의_400으로_내려간다() throws Exception {
    mockMvc
        .perform(
            post("/internal/tools/search-offers")
                .header("X-Internal-API-Key", INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"destination\":\"\",\"travelers\":0}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.isSuccess").value(false))
        .andExpect(jsonPath("$.code").value("COMMON400_1"))
        .andExpect(jsonPath("$.result.destination").exists());
  }

  @Test
  void 판매자_서버에_닿지_못하면_502로_알린다() throws Exception {
    // 판매자 서버 주소가 닿지 않는 곳이다(클래스 위 설정). 연결 실패는 판매자 오류(MERCHANT502_1)다.
    mockMvc
        .perform(
            post("/internal/tools/search-offers")
                .header("X-Internal-API-Key", INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"destination":"Osaka","startDate":"2026-12-01","endDate":"2026-12-03","travelers":2}
                    """))
        .andExpect(status().isBadGateway())
        .andExpect(jsonPath("$.isSuccess").value(false))
        .andExpect(jsonPath("$.code").value("MERCHANT502_1"));
  }

  @Test
  void 내부_API는_공유_키가_없으면_로그인했어도_막는다() throws Exception {
    String body = "{\"destination\":\"\",\"travelers\":0}";
    mockMvc
        .perform(
            post("/internal/tools/search-offers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("COMMON401"));
    mockMvc
        .perform(
            post("/internal/tools/search-offers")
                .header("X-Internal-API-Key", INTERNAL_KEY + "x")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isUnauthorized());
    mockMvc
        .perform(
            post("/internal/tools/search-offers")
                .with(jwt())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("COMMON403"));
    // 없는 경로도 키가 없으면 있는지 없는지 알려 주지 않는다
    mockMvc.perform(get("/internal/no-such-path")).andExpect(status().isUnauthorized());
  }

  @Test
  void 없는_경로는_공통_응답_형식의_404로_내려간다() throws Exception {
    mockMvc
        .perform(get("/no-such-path").with(jwt()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("COMMON404"));
  }
}
