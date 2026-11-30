package com.trupass.core.domain.place.client.agent;

import com.trupass.core.domain.place.client.PlaceClientErrors;
import com.trupass.core.domain.place.client.PlaceSelectionClient;
import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * agent 서버의 {@code POST /api/v1/places/select}를 부른다. 검색 추천과 같은 agent({@code
 * trupass.services.agent-base-url})이고 같은 내부 키({@code X-Internal-API-Key})를 쓴다.
 *
 * <p>agent는 후보에 없는 장소만 돌려준 경우 502, LLM 키가 없거나 호출이 실패하면 503, 입력 형식이 틀리면 422를 준다. 모두 {@code
 * PLACE502_3}으로 바꾸고, service는 규칙 순위로 대신 고른다.
 */
public class AgentPlaceSelectionClient implements PlaceSelectionClient {
  static final String PATH = "/api/v1/places/select";
  static final String INTERNAL_KEY_HEADER = "X-Internal-API-Key";
  private static final Logger log = LoggerFactory.getLogger(AgentPlaceSelectionClient.class);

  private final RestClient restClient;

  public AgentPlaceSelectionClient(RestClient restClient, String internalApiKey) {
    if (internalApiKey == null || internalApiKey.isBlank()) {
      log.warn(
          "trupass.services.agent-internal-api-key is empty; place selection will be rejected");
      this.restClient = restClient;
    } else {
      this.restClient =
          restClient.mutate().defaultHeader(INTERNAL_KEY_HEADER, internalApiKey).build();
    }
  }

  @Override
  public boolean enabled() {
    return true;
  }

  @Override
  public PlaceClientResDTO.Selection select(PlaceClientReqDTO.Selection request) {
    PlaceClientResDTO.Selection response;
    try {
      response =
          restClient
              .post()
              .uri(PATH)
              .contentType(MediaType.APPLICATION_JSON)
              .accept(MediaType.APPLICATION_JSON)
              .body(request)
              .retrieve()
              .body(PlaceClientResDTO.Selection.class);
    } catch (RestClientResponseException e) {
      log.warn(
          "agent place selection failed: status={} body={}",
          e.getStatusCode().value(),
          abbreviate(e.getResponseBodyAsString()));
      throw new GeneralException(PlaceErrorCode.SELECTION_FAILED, e);
    } catch (RestClientException e) {
      throw PlaceClientErrors.toException(
          e, PlaceErrorCode.SELECTION_FAILED, PlaceErrorCode.SELECTION_TIMEOUT);
    }
    if (response == null || response.picks() == null) {
      throw new GeneralException(PlaceErrorCode.SELECTION_FAILED);
    }
    return response;
  }

  private static String abbreviate(String body) {
    if (body == null) {
      return "";
    }
    return body.length() <= 300 ? body : body.substring(0, 300) + "…";
  }
}
