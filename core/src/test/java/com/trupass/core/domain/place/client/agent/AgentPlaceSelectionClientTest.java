package com.trupass.core.domain.place.client.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.place.client.dto.PlaceClientReqDTO;
import com.trupass.core.domain.place.client.dto.PlaceClientResDTO;
import com.trupass.core.domain.place.exception.PlaceErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * agent {@code POST /api/v1/places/select} 계약. 요청은 fixtures/place/agent_place_select_request.json과
 * 똑같아야 하고(agent 테스트가 같은 파일을 agent 모델로 읽는다), 응답 fixture는 agent의 {@code PlaceSelectResponse}로 만든 것이다.
 */
class AgentPlaceSelectionClientTest {
  private static final String BASE = "http://agent.test";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final AgentPlaceSelectionClient client =
      new AgentPlaceSelectionClient(builder.build(), "test-key");

  private static String fixture(String name) throws IOException {
    return new ClassPathResource("fixtures/place/" + name)
        .getContentAsString(StandardCharsets.UTF_8);
  }

  /** fixtures/place/agent_place_select_request.json과 같은 요청. */
  static PlaceClientReqDTO.Selection request() {
    PlaceClientReqDTO.SelectionCandidate museum =
        new PlaceClientReqDTO.SelectionCandidate(
            "P1", "国立西洋美術館", "National Museum of Western Art", "art_museum", 437, List.of(1, 2));
    return new PlaceClientReqDTO.Selection(
        "도쿄",
        "上野",
        "미술관과 건축물 탐방, 저녁은 조용한 식당",
        "1. 조용한 곳 위주로",
        List.of(
            new PlaceClientReqDTO.SelectionGroup("fit", "요청 맞춤", List.of(museum)),
            new PlaceClientReqDTO.SelectionGroup(
                "sight",
                "많이 찾는 명소",
                List.of(
                    museum,
                    new PlaceClientReqDTO.SelectionCandidate(
                        "P2", "上野動物園", null, "zoo", 946, List.of())))),
        List.of(
            new PlaceClientReqDTO.SelectionEvidence(
                1, "上野の美術館めぐり", "国立西洋美術館はル・コルビュジエの設計", "a.test"),
            new PlaceClientReqDTO.SelectionEvidence(2, "世界遺産", null, "b.test")),
        3,
        new PlaceClientReqDTO.TravelerProfile(30, List.of("문화 · 예술", "건축 · 도시 산책")));
  }

  @Test
  void 내부_키와_snake_case_JSON으로_부르고_고른_장소를_읽는다() throws IOException {
    server
        .expect(requestTo(BASE + "/api/v1/places/select"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Internal-API-Key", "test-key"))
        .andExpect(
            content().json(fixture("agent_place_select_request.json"), JsonCompareMode.STRICT))
        .andRespond(
            withSuccess(fixture("agent_place_select_response.json"), MediaType.APPLICATION_JSON));

    PlaceClientResDTO.Selection selection = client.select(request());

    server.verify();
    assertThat(selection.phrases()).containsExactly("미술관", "건축물 탐방", "조용한 식당");
    assertThat(selection.areaKo()).isEqualTo("우에노");
    assertThat(selection.llmCalled()).isTrue();
    assertThat(selection.promptTokens()).isEqualTo(1830);
    assertThat(selection.picks())
        .extracting(PlaceClientResDTO.SelectionPick::key, PlaceClientResDTO.SelectionPick::group)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("P1", "fit"),
            org.assertj.core.groups.Tuple.tuple("P2", "sight"));
    PlaceClientResDTO.SelectionPick museum = selection.picks().getFirst();
    assertThat(museum.nameKo()).isEqualTo("국립서양미술관");
    assertThat(museum.fitPhrase()).isEqualTo("건축물 탐방");
    assertThat(museum.evidence()).containsExactly(1, 2);
    assertThat(selection.picks().get(1).fitPhrase()).isNull();
  }

  @Test
  void agent가_거절하거나_응답이_비면_선정_실패다() {
    server
        .expect(requestTo(BASE + "/api/v1/places/select"))
        .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
    assertThatThrownBy(() -> client.select(request()))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SELECTION_FAILED));

    server.reset();
    server
        .expect(requestTo(BASE + "/api/v1/places/select"))
        .andRespond(withSuccess("{\"phrases\":[]}", MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client.select(request()))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SELECTION_FAILED));
  }

  @Test
  void 시간이_넘으면_선정_시간_초과다() {
    server
        .expect(requestTo(BASE + "/api/v1/places/select"))
        .andRespond(withException(new SocketTimeoutException("Read timed out")));

    assertThatThrownBy(() -> client.select(request()))
        .isInstanceOfSatisfying(
            GeneralException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PlaceErrorCode.SELECTION_TIMEOUT));
  }
}
