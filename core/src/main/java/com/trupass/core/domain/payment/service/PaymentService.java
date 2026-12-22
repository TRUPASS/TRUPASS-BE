package com.trupass.core.domain.payment.service;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientReqDTO;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO;
import com.trupass.core.domain.payment.event.PaymentStatusChangedEvent;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/** 결제사 웹훅 처리. PG 호출은 {@link PaymentClient}로만 한다. */
@Service
public class PaymentService {
  private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

  private final PaymentClient paymentClient;
  private final ApplicationEventPublisher eventPublisher;

  public PaymentService(PaymentClient paymentClient, ApplicationEventPublisher eventPublisher) {
    this.paymentClient = paymentClient;
    this.eventPublisher = eventPublisher;
  }

  /**
   * 웹훅 원문을 확인하고 결제 상태 변경을 알린다({@link PaymentStatusChangedEvent}). 우리가 다루지 않는 웹훅은 조용히 받아 넘긴다(실패로 답하면
   * 결제사가 계속 다시 보낸다). 받는 쪽이 던진 예외는 그대로 올려 결제사가 나중에 다시 보내게 한다.
   */
  public void handleWebhook(Map<String, List<String>> headers, byte[] body) {
    PaymentClientResDTO.WebhookEvent event =
        paymentClient.parseWebhook(new PaymentClientReqDTO.Webhook(headers, body));
    PaymentStatusChangedEvent.Status status =
        switch (event.type()) {
          case APPROVED -> PaymentStatusChangedEvent.Status.APPROVED;
          case CANCELLED -> PaymentStatusChangedEvent.Status.CANCELLED;
          case PARTIALLY_CANCELLED -> PaymentStatusChangedEvent.Status.PARTIALLY_CANCELLED;
          case FAILED -> PaymentStatusChangedEvent.Status.FAILED;
          case UNKNOWN -> null;
        };
    if (status == null || event.checkoutId() == null) {
      return;
    }
    log.info("payment webhook received: payment={} status={}", event.paymentId(), status);
    eventPublisher.publishEvent(
        new PaymentStatusChangedEvent(
            event.checkoutId(),
            event.paymentId(),
            status,
            event.cancelledTotal(),
            event.occurredAt()));
  }
}
