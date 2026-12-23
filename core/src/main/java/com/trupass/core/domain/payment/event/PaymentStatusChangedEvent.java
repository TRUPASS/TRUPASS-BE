package com.trupass.core.domain.payment.event;

import com.trupass.core.global.common.Money;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * 결제사가 결제 상태 변경을 알려 왔다(웹훅). 상태는 웹훅 본문이 아니라 결제사에 다시 조회한 값이다. 우리가 부른 취소도 여기로 온다. 받는 쪽이 던지면 웹훅 응답이 실패가
 * 되어 결제사가 나중에 다시 보낸다.
 *
 * <p>payment 도메인이 주문을 직접 부르지 않으려고 이벤트로 알린다(주문 → 결제 방향으로만 의존한다). 같은 이벤트가 여러 번 올 수 있다.
 *
 * @param checkoutId 승인할 때 보낸 주문번호(결제사가 돌려준 값)
 * @param paymentId 결제사가 준 결제 키
 * @param cancelledTotal 지금까지 취소된 금액의 합. 취소가 아니면 null
 */
public record PaymentStatusChangedEvent(
    String checkoutId,
    String paymentId,
    Status status,
    @Nullable Money cancelledTotal,
    Instant occurredAt) {
  public enum Status {
    APPROVED,
    CANCELLED,
    PARTIALLY_CANCELLED,
    FAILED
  }
}
