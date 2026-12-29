package com.trupass.core.domain.autopayment.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.autopayment.entity.enums.AutoPaymentReason;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class PriceWatchTest {
  private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant DEADLINE = Instant.parse("2026-12-02T15:00:00Z");

  private final PriceWatch watch =
      new PriceWatch(
          1L,
          new PriceWatchTerms(
              10L,
              1,
              "도쿄",
              LocalDate.of(2026, 12, 18),
              LocalDate.of(2026, 12, 20),
              450_000,
              "KRW",
              LocalDate.of(2026, 12, 2),
              List.of(3L),
              new PriceWatchSchedule(12, 9, 0),
              3,
              false),
          new PriceWatch.Signature("pws_1", "{}", "{}", 5L, "file#0", "00"),
          NOW);

  @Test
  void 정한_시각이_돼야_회차를_시작한다() {
    assertThat(watch.due(NOW.plus(Duration.ofHours(12)).minusSeconds(1))).isFalse();
    assertThat(watch.due(NOW.plus(Duration.ofHours(12)))).isTrue();
  }

  @Test
  void 가장_싼_가격은_더_쌀_때만_바꾼다() {
    round(11L, 500_000L);
    round(12L, 470_000L);
    round(13L, 490_000L);
    round(14L, null);

    assertThat(watch.getRoundCount()).isEqualTo(4);
    assertThat(watch.getLastAmount()).as("조건을 지킨 조합이 없었다").isNull();
    assertThat(watch.getLowestAmount()).isEqualTo(470_000L);
  }

  private void round(Long searchId, Long amount) {
    watch.searching(searchId, NOW, NOW);
    watch.checked(amount, NOW);
    watch.waitUntil(NOW, NOW);
  }

  @Test
  void 다음_회차는_기한을_넘기지_않는다() {
    watch.searching(11L, NOW, NOW);
    watch.waitUntil(DEADLINE.plusSeconds(1), NOW);
    assertThat(watch.getNextCheckAt()).isEqualTo(DEADLINE);
  }

  @Test
  void 끝난_예약은_다시_바꿀_수_없다() {
    watch.cancel(AutoPaymentReason.USER, NOW);
    assertThat(watch.getStatus()).isEqualTo(PriceWatchStatus.CANCELLED);
    assertThat(watch.due(DEADLINE)).isFalse();

    assertThatThrownBy(() -> watch.searching(11L, NOW, NOW))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> watch.fail(AutoPaymentReason.CARD_UNAVAILABLE, NOW))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> watch.expire(NOW)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 결제로_넘긴_뒤에는_기한이_지나도_만료시키지_않는다() {
    watch.searching(11L, NOW, NOW);
    watch.buying(NOW);
    assertThat(watch.due(DEADLINE)).isFalse();
    assertThatThrownBy(() -> watch.expire(DEADLINE)).isInstanceOf(IllegalStateException.class);
    watch.completed(NOW);
    assertThat(watch.getStatus()).isEqualTo(PriceWatchStatus.COMPLETED);
  }
}
