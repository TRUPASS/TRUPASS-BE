package com.trupass.core.domain.search.client.fx;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.trupass.core.domain.search.client.FxRateClient;
import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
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
 * Frankfurter v2 환율(키 없음, 유럽중앙은행 등 기관 고시 값). USD 기준 표를 한 번에 받는다.
 *
 * <ul>
 *   <li>{@code GET /v2/rates?base=USD&quotes=...}의 응답은 {@code {date, base, quote, rate}} 배열이다.
 *   <li>비었거나, 기준 통화가 USD가 아니거나, 통화 코드·값이 이상하거나, 같은 통화가 두 번 오거나, KRW가 없으면 쓰지 않는다.
 *   <li>기준 시각은 가장 이른 {@code date}의 0시(UTC)다. 리다이렉트는 따라가지 않는다.
 *   <li>실패는 모두 빈 값이다. 예외 메시지는 남기지 않는다.
 * </ul>
 */
public final class FrankfurterFxRateClient implements FxRateClient {
  public static final String SOURCE = "FRANKFURTER";
  static final String QUOTES = "KRW,USD,EUR,GBP,JPY,CNY,HKD,TWD,MOP,SGD,THB,VND,PHP,MYR,IDR";

  private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Logger log = LoggerFactory.getLogger(FrankfurterFxRateClient.class);

  private final RestClient restClient;

  public FrankfurterFxRateClient(RestClient restClient) {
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
              // 통화 목록은 고정 상수라 템플릿 변수로 넘기지 않는다. 변수로 넘기면 쉼표가 %2C로 바뀐다.
              .uri("/v2/rates?base=USD&quotes=" + QUOTES)
              .accept(MediaType.APPLICATION_JSON)
              .retrieve()
              .toEntity(byte[].class);
      byte[] body = response.getBody();
      if (!response.getStatusCode().is2xxSuccessful() || body == null || body.length == 0) {
        log.debug("fx source failed: {} status={}", SOURCE, response.getStatusCode().value());
        return Optional.empty();
      }
      return toRates(List.of(JSON.readValue(body, Rate[].class)));
    } catch (RuntimeException e) {
      log.debug("fx source failed: {} {}", SOURCE, e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  private static Optional<FxClientResDTO.UsdRates> toRates(List<Rate> rates) {
    if (rates.isEmpty()) {
      return Optional.empty();
    }
    Map<String, BigDecimal> unitsPerUsd = new HashMap<>();
    LocalDate earliest = null;
    for (Rate rate : rates) {
      if (rate == null
          || !"USD".equals(rate.base())
          || rate.quote() == null
          || !CURRENCY.matcher(rate.quote()).matches()
          || rate.rate() == null
          || rate.rate().signum() <= 0
          || rate.date() == null
          || unitsPerUsd.putIfAbsent(rate.quote(), rate.rate()) != null) {
        return Optional.empty();
      }
      LocalDate date = LocalDate.parse(rate.date());
      if (earliest == null || date.isBefore(earliest)) {
        earliest = date;
      }
    }
    if (!unitsPerUsd.containsKey("KRW")) {
      return Optional.empty();
    }
    Instant asOf = earliest.atStartOfDay(ZoneOffset.UTC).toInstant();
    return Optional.of(new FxClientResDTO.UsdRates(SOURCE, asOf, unitsPerUsd, null));
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Rate(String date, String base, String quote, BigDecimal rate) {}
}
