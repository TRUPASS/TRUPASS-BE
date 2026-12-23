package com.trupass.core.domain.ops.client.webhook;

import com.trupass.core.domain.ops.client.OpsAlertClient;
import com.trupass.core.domain.ops.client.OpsAlertException;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Slack 수신 웹훅. Discord는 웹훅 주소 끝에 {@code /slack}을 붙이면 같은 모양을 받는다.
 *
 * <p>주소를 아는 사람은 누구나 채널에 글을 쓸 수 있다. 주소를 로그에 남기지 않도록 호출 로그를 남기는 공통 인터셉터가 없는 {@code RestClient}를 받고,
 * 주소가 든 예외 메시지도 옮기지 않는다.
 */
public class WebhookOpsAlertClient implements OpsAlertClient {
  private final RestClient restClient;

  /**
   * @param restClient 웹훅 주소를 baseUrl로 넣은 것
   */
  public WebhookOpsAlertClient(RestClient restClient) {
    this.restClient = restClient;
  }

  @Override
  public boolean enabled() {
    return true;
  }

  @Override
  public void send(String text) {
    try {
      restClient
          .post()
          .contentType(MediaType.APPLICATION_JSON)
          .body(Map.of("text", text))
          .retrieve()
          .toBodilessEntity();
    } catch (RestClientResponseException e) {
      throw new OpsAlertException("status " + e.getStatusCode().value());
    } catch (RestClientException e) {
      throw new OpsAlertException(e.getClass().getSimpleName());
    }
  }
}
