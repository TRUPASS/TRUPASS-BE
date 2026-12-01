package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 원화 환산에 쓰는 한 시점의 환율. 통화 1단위당 원이다.
 *
 * @param krwPerUnit 통화 코드별 1단위당 원. KRW는 1이다.
 * @param sources 값을 하나라도 가져온 환율표의 공급원 이름(물어본 순서). 고정 환율만 쓰면 비어 있다.
 * @param builtAt 이 환율을 만든 시각. 고정 환율만 쓰면 null이다.
 */
record FxSnapshot(Map<String, BigDecimal> krwPerUnit, List<String> sources, Instant builtAt) {
  /** 교차 환율 계산 정밀도. 중간에 원 단위로 반올림하지 않고, 원화 금액을 낼 때 한 번만 반올림한다. */
  static final MathContext CROSS = new MathContext(16, RoundingMode.HALF_UP);

  FxSnapshot {
    krwPerUnit = Map.copyOf(krwPerUnit);
    sources = List.copyOf(sources);
  }

  /**
   * 고정 환율만. 값마다 0보다 커야 한다(IllegalStateException "trupass.search.krw-rates." + currency + " must be
   * > 0").
   */
  static FxSnapshot fixed(Map<String, BigDecimal> fixed) {
    fixed.forEach((currency, rate) -> {
      if (rate == null || rate.signum() <= 0) {
        throw new IllegalStateException("trupass.search.krw-rates." + currency + " must be > 0");
      }
    });
    Map<String, BigDecimal> rates = new HashMap<>(fixed);
    rates.put(Money.KRW, BigDecimal.ONE);
    return new FxSnapshot(rates, List.of(), null);
  }

  /** 앞선 표부터 보고, KRW와 그 통화가 모두 있으면 t[KRW] / t[X]. 없으면 고정 환율. KRW는 1. */
  static FxSnapshot build(
      List<FxClientResDTO.UsdRates> tables, Map<String, BigDecimal> fixed, Instant now) {
    Set<String> currencies = new LinkedHashSet<>();
    tables.forEach(table -> currencies.addAll(table.unitsPerUsd().keySet()));
    currencies.addAll(fixed.keySet());
    currencies.remove(Money.KRW);

    Map<String, BigDecimal> rates = new HashMap<>();
    Set<String> used = new LinkedHashSet<>();
    for (String currency : currencies) {
      BigDecimal rate = null;
      for (FxClientResDTO.UsdRates table : tables) {
        BigDecimal krw = table.unitsPerUsd().get(Money.KRW);
        BigDecimal units = table.unitsPerUsd().get(currency);
        if (krw != null && units != null && krw.signum() > 0 && units.signum() > 0) {
          rate = krw.divide(units, CROSS);
          used.add(table.source());
          break;
        }
      }
      if (rate == null) {
        rate = fixed.get(currency);
      }
      if (rate != null && rate.signum() > 0) {
        rates.put(currency, rate);
      }
    }
    rates.put(Money.KRW, BigDecimal.ONE);
    List<String> sources = new ArrayList<>();
    tables.stream()
        .map(FxClientResDTO.UsdRates::source)
        .filter(used::contains)
        .forEach(sources::add);
    return new FxSnapshot(rates, sources.stream().distinct().toList(), now);
  }

  /** 통화 1단위당 원. 모르는 통화면 비어 있다. */
  Optional<BigDecimal> rate(String currency) {
    return Optional.ofNullable(krwPerUnit.get(currency));
  }
}
