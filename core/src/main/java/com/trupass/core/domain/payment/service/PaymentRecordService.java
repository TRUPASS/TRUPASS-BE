package com.trupass.core.domain.payment.service;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.exception.PaymentErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

/** 결제사에 남아 있는 결제 기록 조회. 원장과 맞춰 보는 쪽(결제 대사)이 쓴다. 트랜잭션을 열지 않는다(규칙 6). */
@Service
public class PaymentRecordService {
  private final PaymentClient paymentClient;

  public PaymentRecordService(PaymentClient paymentClient) {
    this.paymentClient = paymentClient;
  }

  /** 거래가 있었던 결제와 그 주문번호. */
  public record PaidOrder(String paymentId, String orderNo) {}

  /** 결제 하나에서 지금까지 승인된 금액과 취소된 금액. */
  public record Totals(long paid, long refunded) {}

  /** 지난 결제를 조회할 수 있는 결제사인가({@link PaymentClient#supportsRecords}). */
  public boolean available() {
    return paymentClient.supportsRecords();
  }

  public String provider() {
    return paymentClient.provider();
  }

  /** {@code from}부터 {@code to} 전까지 승인이나 취소가 있었던 결제. 한 결제에 거래가 여러 번이어도 한 번만 나온다. */
  public List<PaidOrder> between(Instant from, Instant to) {
    return paymentClient.transactions(from, to).stream()
        .map(t -> new PaidOrder(t.paymentId(), t.checkoutId()))
        .distinct()
        .toList();
  }

  /** 결제 하나의 지금까지 합계. 결제사에 없는 결제면 0이다(결제된 적이 없다). */
  public Totals totals(String paymentId) {
    try {
      PaymentClientResDTO.PaymentTotals totals = paymentClient.totals(paymentId);
      return new Totals(totals.paid().amount(), totals.cancelled().amount());
    } catch (GeneralException e) {
      if (e.getErrorCode() == PaymentErrorCode.PAYMENT_NOT_FOUND) {
        return new Totals(0, 0);
      }
      throw e;
    }
  }
}
