package com.trupass.mockmerchant;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Mock 판매자 설정.
 *
 * @param holdTtl hold가 자동 만료되기까지의 시간.
 * @param timeoutDelay {@code X-Mock-Fail: TIMEOUT}일 때 응답 전에 멈춰 있는 시간. core의 읽기 타임아웃(5s)보다 길어야 한다.
 * @param quoteTtl 견적이 만료되기까지의 시간. 이 안에 hold를 잡아야 한다.
 * @param cancelFreeWindow 예약을 확정한 뒤 수수료 없이 취소할 수 있는 시간. core는 주문이 실패하면 방금 확정한 예약을 취소해 전액을 돌려받으므로,
 *     되돌리기에 걸리는 시간(몇 분)보다 길어야 한다.
 * @param cancelFeePercent 그 뒤에 취소하면 떼는 수수료(예약 금액의 %, 0~100). 1원 미만은 버린다.
 */
@ConfigurationProperties("mock")
public record MockMerchantProperties(
    @DefaultValue("10m") Duration holdTtl,
    @DefaultValue("30s") Duration timeoutDelay,
    @DefaultValue("15m") Duration quoteTtl,
    @DefaultValue("24h") Duration cancelFreeWindow,
    @DefaultValue("10") int cancelFeePercent) {
  public MockMerchantProperties {
    if (cancelFeePercent < 0 || cancelFeePercent > 100) {
      throw new IllegalArgumentException("mock.cancel-fee-percent must be 0~100");
    }
  }
}
