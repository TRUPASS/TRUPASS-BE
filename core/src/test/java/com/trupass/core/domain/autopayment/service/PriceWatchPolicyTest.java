package com.trupass.core.domain.autopayment.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.trupass.core.domain.autopayment.entity.PriceWatchSchedule;
import org.junit.jupiter.api.Test;

class PriceWatchPolicyTest {
  private static final PriceWatchPolicy LAST_MINUTE =
      new PriceWatchPolicy() {
        @Override
        int pickMinute() {
          return 59;
        }
      };

  @Test
  void 고른_시간대_안에서_분만_정한다() {
    assertThat(LAST_MINUTE.spread(new PriceWatchSchedule(12, 9, 0), false))
        .isEqualTo(new PriceWatchSchedule(12, 9, 59));
  }

  @Test
  void 밤_결제에_동의하지_않았으면_22시대에는_일찍_검색한다() {
    assertThat(LAST_MINUTE.spread(new PriceWatchSchedule(24, 22, 0), false).minute()).isEqualTo(29);
    assertThat(LAST_MINUTE.spread(new PriceWatchSchedule(12, 10, 0), false).minute()).isEqualTo(29);
    assertThat(LAST_MINUTE.spread(new PriceWatchSchedule(24, 22, 0), true).minute()).isEqualTo(59);
  }

  @Test
  void 분은_언제나_0에서_59_사이다() {
    PriceWatchPolicy policy = new PriceWatchPolicy();
    for (int i = 0; i < 1000; i++) {
      assertThat(policy.pickMinute()).isBetween(0, 59);
    }
  }
}
