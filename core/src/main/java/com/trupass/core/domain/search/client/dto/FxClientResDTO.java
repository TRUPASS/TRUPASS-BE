package com.trupass.core.domain.search.client.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/** 환율 공급원 응답을 공급원과 상관없는 모양으로 옮긴 것. */
public final class FxClientResDTO {
  private FxClientResDTO() {}

  /**
   * USD 1단위당 각 통화의 값.
   *
   * @param source 환율표를 준 공급원 이름.
   * @param asOf 공급원이 밝힌 기준 시각.
   * @param unitsPerUsd 통화 코드별 USD 1단위당 값. 모두 0보다 크다.
   * @param endOfLife 공급원이 이 시각 뒤로는 쓰지 말라고 알린 시각. 없으면 null이다.
   */
  public record UsdRates(
      String source, Instant asOf, Map<String, BigDecimal> unitsPerUsd, Instant endOfLife) {
    public UsdRates {
      unitsPerUsd = Map.copyOf(unitsPerUsd);
    }
  }
}
