package com.trupass.core.domain.search.client.fx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Frankfurter v2 환율 요청과 검증. 픽스처(fixtures/fx/frankfurter_v2_*.json)와 테스트 안의 본문은 모두 문서 모양을 따른 합성
 * 데이터다(값은 테스트용으로 고른 것).
 */
class FrankfurterFxRateClientTest {
  private static final String BASE = "https://frankfurter.test";
  private static final String URL =
      BASE
          + "/v2/rates?base=USD&quotes=KRW,USD,EUR,GBP,JPY,CNY,HKD,TWD,MOP,SGD,THB,VND,PHP,MYR,IDR";

  private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final FrankfurterFxRateClient client = new FrankfurterFxRateClient(builder.build());

  @Test
  void USD_기준_환율표를_요청하고_통화별_값으로_읽는다() {
    server
        .expect(requestTo(URL))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                fixture("fixtures/fx/frankfurter_v2_rates_usd.json"), MediaType.APPLICATION_JSON));

    Optional<FxClientResDTO.UsdRates> rates = client.latest();

    server.verify();
    assertThat(rates).isPresent();
    assertThat(rates.get().source())
        .isEqualTo(FrankfurterFxRateClient.SOURCE)
        .isEqualTo("FRANKFURTER");
    assertThat(rates.get().asOf()).isEqualTo(Instant.parse("2026-11-30T00:00:00Z"));
    assertThat(rates.get().endOfLife()).isNull();
    assertThat(rates.get().unitsPerUsd().get("KRW"))
        .isEqualByComparingTo(new BigDecimal("1333.43"));
    assertThat(rates.get().unitsPerUsd().get("JPY")).isEqualByComparingTo(new BigDecimal("159.58"));
    assertThat(rates.get().unitsPerUsd()).hasSize(8);
    assertThat(client.source()).isEqualTo("FRANKFURTER");
  }

  @Test
  void 기준일이_다르면_가장_이른_날을_기준_시각으로_쓴다() {
    respond(
        "[{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"KRW\",\"rate\":1333.43},"
            + "{\"date\":\"2026-11-27\",\"base\":\"USD\",\"quote\":\"TWD\",\"rate\":32.9}]");

    assertThat(client.latest())
        .get()
        .extracting(FxClientResDTO.UsdRates::asOf)
        .isEqualTo(Instant.parse("2026-11-27T00:00:00Z"));
  }

  @Test
  void KRW가_없으면_쓰지_않는다() {
    respond("[{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"EUR\",\"rate\":0.91386}]");

    assertThat(client.latest()).isEmpty();
  }

  @Test
  void 빈_배열이면_쓰지_않는다() {
    respond("[]");

    assertThat(client.latest()).isEmpty();
  }

  @Test
  void 기준_통화가_USD가_아니면_쓰지_않는다() {
    respond(
        "[{\"date\":\"2026-11-30\",\"base\":\"EUR\",\"quote\":\"KRW\",\"rate\":1459.1},"
            + "{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"JPY\",\"rate\":159.58}]");

    assertThat(client.latest()).isEmpty();
  }

  @Test
  void 통화가_겹치면_쓰지_않는다() {
    respond(
        "[{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"KRW\",\"rate\":1333.43},"
            + "{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"KRW\",\"rate\":1400}]");

    assertThat(client.latest()).isEmpty();
  }

  @Test
  void 값이_0_이하이거나_통화_코드가_이상하면_쓰지_않는다() {
    respond(
        "[{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"KRW\",\"rate\":1333.43},"
            + "{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"JPY\",\"rate\":0}]");
    assertThat(client.latest()).isEmpty();

    server.reset();
    respond(
        "[{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"KRW\",\"rate\":1333.43},"
            + "{\"date\":\"2026-11-30\",\"base\":\"USD\",\"quote\":\"jpy\",\"rate\":159.58}]");
    assertThat(client.latest()).isEmpty();
  }

  @Test
  void _422를_주면_빈_값이다() {
    server
        .expect(requestTo(URL))
        .andRespond(
            withStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .contentType(MediaType.APPLICATION_JSON)
                .body(fixture("fixtures/fx/frankfurter_v2_422.json")));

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

  @Test
  void 리다이렉트를_주면_따라가지_않고_빈_값이다() {
    server
        .expect(requestTo(URL))
        .andRespond(withStatus(HttpStatus.FOUND).location(URI.create("https://elsewhere.test/")));

    assertThat(client.latest()).isEmpty();
    server.verify();
  }

  @Test
  void 본문을_읽을_수_없으면_빈_값이다() {
    respond("<html>maintenance</html>");

    assertThat(client.latest()).isEmpty();
  }

  private void respond(String body) {
    server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
  }

  static String fixture(String path) {
    try {
      return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
