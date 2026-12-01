package com.trupass.core.domain.search.client.fx;

import static com.trupass.core.domain.search.client.fx.FrankfurterFxRateClientTest.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * ExchangeRate-API({@code open.er-api.com}) 최신 환율 요청과 검증. 픽스처(fixtures/fx/er_*.json)와 테스트 안의 본문은 문서
 * 모양을 따른 합성 데이터다.
 */
class OpenErApiFxRateClientTest {
  private static final String BASE = "https://er.test";
  private static final String URL = BASE + "/v6/latest/USD";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final OpenErApiFxRateClient client = new OpenErApiFxRateClient(builder.build());

  @Test
  void 최신_환율을_요청하고_마지막_갱신_시각을_기준으로_읽는다() {
    server
        .expect(requestTo(URL))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(fixture("fixtures/fx/er_latest_usd.json"), MediaType.APPLICATION_JSON));

    Optional<FxClientResDTO.UsdRates> rates = client.latest();

    server.verify();
    assertThat(rates).isPresent();
    assertThat(rates.get().source()).isEqualTo("EXCHANGERATE_API");
    assertThat(rates.get().asOf()).isEqualTo(Instant.ofEpochSecond(1795996952));
    assertThat(rates.get().endOfLife()).isNull();
    assertThat(rates.get().unitsPerUsd().get("KRW"))
        .isEqualByComparingTo(new BigDecimal("1334.281525"));
    assertThat(rates.get().unitsPerUsd()).containsOnlyKeys("USD", "EUR", "JPY", "KRW");
    assertThat(client.source()).isEqualTo(OpenErApiFxRateClient.SOURCE);
  }

  @Test
  void result가_error면_빈_값이다() {
    server
        .expect(requestTo(URL))
        .andRespond(withSuccess(fixture("fixtures/fx/er_error.json"), MediaType.APPLICATION_JSON));

    assertThat(client.latest()).isEmpty();
  }

  @Test
  void 기준_통화가_USD가_아니거나_KRW가_없으면_빈_값이다() {
    respond(
        "{\"result\":\"success\",\"time_last_update_unix\":1795996952,\"time_eol_unix\":0,"
            + "\"base_code\":\"EUR\",\"rates\":{\"EUR\":1,\"KRW\":1459.3}}");
    assertThat(client.latest()).isEmpty();

    server.reset();
    respond(
        "{\"result\":\"success\",\"time_last_update_unix\":1795996952,\"time_eol_unix\":0,"
            + "\"base_code\":\"USD\",\"rates\":{\"USD\":1,\"EUR\":0.914315}}");
    assertThat(client.latest()).isEmpty();

    server.reset();
    respond(
        "{\"result\":\"success\",\"time_last_update_unix\":1795996952,\"time_eol_unix\":0,"
            + "\"base_code\":\"USD\",\"rates\":{\"USD\":1,\"KRW\":0}}");
    assertThat(client.latest()).isEmpty();
  }

  @Test
  void 값이_0_이하이거나_통화_코드가_이상한_항목만_버린다() {
    respond(
        "{\"result\":\"success\",\"time_last_update_unix\":1795996952,\"time_eol_unix\":0,"
            + "\"base_code\":\"USD\",\"rates\":{\"USD\":1,\"KRW\":1334.28,\"XAG\":-1,\"eur\":0.9}}");

    assertThat(client.latest())
        .get()
        .extracting(FxClientResDTO.UsdRates::unitsPerUsd)
        .satisfies(rates -> assertThat(rates).containsOnlyKeys("USD", "KRW"));
  }

  @Test
  void 종료_예정_시각을_알려_주면_같이_넘긴다() {
    respond(
        "{\"result\":\"success\",\"time_last_update_unix\":1795996952,\"time_eol_unix\":1798761600,"
            + "\"base_code\":\"USD\",\"rates\":{\"USD\":1,\"KRW\":1334.281525}}");

    assertThat(client.latest())
        .get()
        .extracting(FxClientResDTO.UsdRates::endOfLife)
        .isEqualTo(Instant.ofEpochSecond(1798761600));
  }

  @Test
  void _429를_주면_빈_값이다() {
    server
        .expect(requestTo(URL))
        .andRespond(
            withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"result\":\"error\",\"error-type\":\"rate-limited\"}"));

    assertThat(client.latest()).isEmpty();
    server.verify();
  }

  @Test
  void 응답이_늦으면_빈_값이다() {
    server
        .expect(requestTo(URL))
        .andRespond(withException(new SocketTimeoutException("read timed out")));

    assertThat(client.latest()).isEmpty();
  }

  private void respond(String body) {
    server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
  }
}
