package com.trupass.core.domain.search.client.fx;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.trupass.core.domain.search.client.FxRateClient;
import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * ExchangeRate-API 무료 환율({@code open.er-api.com}, 키 없음). 쓰면 화면에 출처를 밝혀야 한다(FE 푸터 "Rates By Exchange
 * Rate API").
 *
 * <ul>
 *   <li>{@code GET /v6/latest/USD}. {@code result}가 success이고 기준 통화가 USD이며 KRW 값이 0보다 커야 쓴다.
 *   <li>0 이하 값과 이상한 통화 코드는 버린다. 기준 시각은 {@code time_last_update_unix}이다.
 *   <li>{@code time_eol_unix}가 0보다 크면 그 시각 뒤로는 쓰지 않도록 같이 넘긴다.
 *   <li>실패는 모두 빈 값이다. 예외 메시지는 남기지 않는다.
 * </ul>
 */
public final class OpenErApiFxRateClient implements FxRateClient {
  public static final String SOURCE = "EXCHANGERATE_API";

  private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Logger log = LoggerFactory.getLogger(OpenErApiFxRateClient.class);

  private final RestClient restClient;

  public OpenErApiFxRateClient(RestClient restClient) {
    this.restClient = restClient;
  }

  @Override
  public String source() {
    return SOURCE;
  }

  @Override
  public Optional<FxClientResDTO.UsdRates> latest() {
    try {
      ResponseEntity<byte[]> response =
          restClient
              .get()
              .uri("/v6/latest/USD")
              .accept(MediaType.APPLICATION_JSON)
              .retrieve()
              .toEntity(byte[].class);
      byte[] body = response.getBody();
      if (!response.getStatusCode().is2xxSuccessful() || body == null || body.length == 0) {
        log.debug("fx source failed: {} status={}", SOURCE, response.getStatusCode().value());
        return Optional.empty();
      }
      return toRates(JSON.readValue(body, Latest.class));
    } catch (RuntimeException e) {
      log.debug("fx source failed: {} {}", SOURCE, e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  private static Optional<FxClientResDTO.UsdRates> toRates(Latest latest) {
    if (latest == null
        || !"success".equals(latest.result())
        || !"USD".equals(latest.baseCode())
        || latest.rates() == null
        || latest.timeLastUpdateUnix() == null) {
      return Optional.empty();
    }
    Map<String, BigDecimal> unitsPerUsd = new HashMap<>();
    latest
        .rates()
        .forEach((currency, rate) -> {
          if (currency != null
              && CURRENCY.matcher(currency).matches()
              && rate != null
              && rate.signum() > 0) {
            unitsPerUsd.put(currency, rate);
          }
        });
    if (!unitsPerUsd.containsKey("KRW")) {
      return Optional.empty();
    }
    Instant asOf = Instant.ofEpochSecond(latest.timeLastUpdateUnix());
    Long eol = latest.timeEolUnix();
    Instant endOfLife = eol != null && eol > 0 ? Instant.ofEpochSecond(eol) : null;
    return Optional.of(new FxClientResDTO.UsdRates(SOURCE, asOf, unitsPerUsd, endOfLife));
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Latest(
      String result,
      @JsonProperty("base_code") String baseCode,
      @JsonProperty("time_last_update_unix") Long timeLastUpdateUnix,
      @JsonProperty("time_eol_unix") Long timeEolUnix,
      Map<String, BigDecimal> rates) {}
}
