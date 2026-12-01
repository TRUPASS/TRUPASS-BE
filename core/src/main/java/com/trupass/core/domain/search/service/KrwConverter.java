package com.trupass.core.domain.search.service;

import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 외화 금액을 원화로 바꾼다. 예산 비교와 정렬에만 쓰고, 원래 통화 금액은 따로 남긴다.
 *
 * <p>환율은 {@link LiveFxRates}가 주는 값이다(통화 1단위당 원). 실시간 환율이 꺼져 있거나 못 받으면 {@code
 * trupass.search.krw-rates}의 고정값이다. 원 단위 미만은 한 번만 반올림한다(HALF_UP). 돈 계산이라 리뷰어 2명 규칙 대상이다.
 */
@Component
public class KrwConverter {
  private static final Logger log = LoggerFactory.getLogger(KrwConverter.class);

  private final Supplier<FxSnapshot> rates;

  /** 환율이 없다고 이미 WARN을 남긴 통화. 통화마다 한 번만 남긴다. */
  private final Set<String> warned = ConcurrentHashMap.newKeySet();

  /** 생성자가 여럿이라 Spring이 고를 쪽을 표시한다. 아래 생성자는 테스트용이다. */
  @Autowired
  public KrwConverter(LiveFxRates live) {
    this(live::current);
  }

  KrwConverter(Map<String, BigDecimal> rates) {
    FxSnapshot fixed = FxSnapshot.fixed(rates);
    this.rates = () -> fixed;
  }

  KrwConverter(Supplier<FxSnapshot> rates) {
    this.rates = rates;
  }

  /**
   * USD 401.40(40140) × 1400 → 561,960원. 환율이 없는 통화면 {@link IllegalStateException}("no KRW rate
   * configured for X").
   */
  public Money toKrw(Money money) {
    if (Money.KRW.equals(money.currency())) {
      return money;
    }
    BigDecimal rate =
        rates
            .get()
            .rate(money.currency())
            .orElseThrow(
                () -> new IllegalStateException("no KRW rate configured for " + money.currency()));
    return convert(money, rate);
  }

  /** 환율이 없는 통화면 비어 있다. 통화마다 한 번만 WARN을 남긴다("no KRW rate for {}; offers skipped"). */
  public Optional<Money> tryToKrw(Money money) {
    if (Money.KRW.equals(money.currency())) {
      return Optional.of(money);
    }
    Optional<BigDecimal> rate = rates.get().rate(money.currency());
    if (rate.isEmpty()) {
      if (warned.add(money.currency())) {
        log.warn("no KRW rate for {}; offers skipped", money.currency());
      }
      return Optional.empty();
    }
    return Optional.of(convert(money, rate.get()));
  }

  private static Money convert(Money money, BigDecimal rate) {
    BigDecimal krw = money.toDecimal().multiply(rate).setScale(0, RoundingMode.HALF_UP);
    return Money.krw(krw.longValueExact());
  }
}
