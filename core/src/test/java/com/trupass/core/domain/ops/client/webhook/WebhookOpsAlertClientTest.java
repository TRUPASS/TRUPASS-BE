package com.trupass.core.domain.ops.client.webhook;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.ops.client.OpsAlertException;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class WebhookOpsAlertClientTest {
  private static final String URL = "https://hooks.example.com/services/T0/B0/secret";

  private MockRestServiceServer server;
  private WebhookOpsAlertClient client;

  @BeforeEach
  void setUp() {
    RestClient.Builder builder = RestClient.builder().baseUrl(URL);
    server = MockRestServiceServer.bindTo(builder).build();
    client = new WebhookOpsAlertClient(builder.build());
  }

  @Test
  void 설정한_주소_그대로_text에_담아_보낸다() {
    server
        .expect(requestTo(URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(content().json("{\"text\":\"주문 확인 필요\\n둘째 줄\"}"))
        .andRespond(withSuccess());

    client.send("주문 확인 필요\n둘째 줄");

    server.verify();
  }

  @Test
  void 실패해도_예외에_웹훅_주소를_담지_않는다() {
    server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
    assertThatThrownBy(() -> client.send("x"))
        .isInstanceOf(OpsAlertException.class)
        .hasMessage("status 404")
        .hasNoCause();

    server.reset();
    server.expect(requestTo(URL)).andRespond(withException(new IOException("refused")));
    assertThatThrownBy(() -> client.send("x"))
        .isInstanceOf(OpsAlertException.class)
        .hasMessage("ResourceAccessException")
        .hasNoCause();
  }
}
