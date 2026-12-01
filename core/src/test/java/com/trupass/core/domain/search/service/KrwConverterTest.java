package com.trupass.core.domain.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.search.client.dto.FxClientResDTO;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 실시간 환율 값은 Frankfurter 문서 모양을 따른 합성 데이터(fixtures/fx/frankfurter_v2_rates_usd.json과 같은 값)다. */
class KrwConverterTest {
  private static final Instant NOW = Instant.parse("2026-11-30T16:10:36Z");

  /** USD 1단위당 값. 2026-11-30 기준. */
  private static final FxClientResDTO.UsdRates FRANKFURTER =
      new FxClientResDTO.UsdRates(
          "FRANKFURTER",
          Instant.parse("2026-11-30T00:00:00Z"),
          Map.of(
              "EUR", new BigDecimal("0.91386"),
              "GBP", new BigDecimal("0.76285"),
              "JPY", new BigDecimal("159.58"),
              "KRW", new BigDecimal("1333.43"),
              "THB", new BigDecimal("33.91"),
              "TWD", new BigDecimal("32.964"),
              "USD", new BigDecimal("1.0"),
              "VND", new BigDecimal("25879")),
          null);

  private final KrwConverter live =
      new KrwConverter(
          () -> FxSnapshot.build(List.of(FRANKFURTER), Map.of("USD", new BigDecimal("1400")), NOW));

  @Test
  void 외화를_고정_환율로_원화로_바꾼다() {
    KrwConverter converter = new KrwConverter(Map.of("USD", new BigDecimal("1400")));

    // USD 401.40 × 1400 = 561,960원
    assertThat(converter.toKrw(new Money(40140, "USD"))).isEqualTo(Money.krw(561960));
  }

  @Test
  void 원_미만은_반올림한다() {
    // 0.01달러 × 1450 = 14.5원 → 15원(HALF_UP). HALF_EVEN이면 14원이 된다.
    assertThat(new KrwConverter(Map.of("USD", new BigDecimal("1450"))).toKrw(new Money(1, "USD")))
        .isEqualTo(Money.krw(15));
    // 0.01달러 × 1440 = 14.4원 → 14원
    assertThat(new KrwConverter(Map.of("USD", new BigDecimal("1440"))).toKrw(new Money(1, "USD")))
        .isEqualTo(Money.krw(14));
  }

  @Test
  void 소수_자리가_없는_통화도_바꾼다() {
    KrwConverter converter = new KrwConverter(Map.of("JPY", new BigDecimal("9.2")));

    assertThat(converter.toKrw(new Money(10000, "JPY"))).isEqualTo(Money.krw(92000));
  }

  @Test
  void 원화는_그대로_돌려준다() {
    assertThat(new KrwConverter(Map.of()).toKrw(Money.krw(388805))).isEqualTo(Money.krw(388805));
  }

  @Test
  void 환율이_없는_통화는_짐작하지_않고_실패한다() {
    KrwConverter converter = new KrwConverter(Map.of("USD", new BigDecimal("1400")));

    assertThatThrownBy(() -> converter.toKrw(new Money(100, "EUR")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("EUR");
  }

  @Test
  void 환율이_0_이하면_애플리케이션이_뜨지_않는다() {
    assertThatThrownBy(() -> new KrwConverter(Map.of("USD", BigDecimal.ZERO)))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new KrwConverter(Map.of("USD", new BigDecimal("-1"))))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void USD_기준_환율표로_원화를_계산한다() {
    // USD 401.40 × 1333.43 = 535,238.8 → 535,239원
    assertThat(live.toKrw(new Money(40140, "USD"))).isEqualTo(Money.krw(535_239));
    // EUR 100.00 × (1333.43 / 0.91386)
    assertThat(live.toKrw(new Money(10000, "EUR"))).isEqualTo(Money.krw(145_912));
    assertThat(live.toKrw(new Money(100000, "TWD"))).isEqualTo(Money.krw(40_451));
    assertThat(live.toKrw(new Money(100000, "THB"))).isEqualTo(Money.krw(39_323));
    assertThat(live.toKrw(new Money(1_000_000, "VND"))).isEqualTo(Money.krw(51_526));
    assertThat(live.tryToKrw(new Money(40140, "USD"))).contains(Money.krw(535_239));
  }

  @Test
  void 교차_환율은_중간에_반올림하지_않는다() {
    // 1333.43 / 159.58 = 8.35587…원. 원 단위로 먼저 반올림하면 80,000원이 된다.
    assertThat(live.toKrw(new Money(10000, "JPY"))).isEqualTo(Money.krw(83_559));
  }

  @Test
  void 환율이_없는_통화는_빈_값이다() {
    assertThat(live.tryToKrw(new Money(100, "XYZ"))).isEmpty();
    assertThat(live.tryToKrw(Money.krw(1000))).contains(Money.krw(1000));
    assertThatThrownBy(() -> live.toKrw(new Money(100, "XYZ")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("no KRW rate configured for XYZ");
  }
}
