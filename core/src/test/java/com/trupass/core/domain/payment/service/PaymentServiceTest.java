package com.trupass.core.domain.payment.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.payment.client.PaymentClient;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO.WebhookEvent;
import com.trupass.core.domain.payment.client.dto.PaymentClientResDTO.WebhookEventType;
import com.trupass.core.domain.payment.event.PaymentStatusChangedEvent;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

/** 웹훅 → 결제 상태 변경 이벤트. */
class PaymentServiceTest {
  private static final Instant AT = Instant.parse("2026-12-01T00:00:00Z");

  private final PaymentClient client = mock(PaymentClient.class);
  private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
  private final PaymentService service = new PaymentService(client, publisher);

  @Test
  void 취소_웹훅을_이벤트로_알린다() {
    given(client.parseWebhook(any()))
        .willReturn(
            new WebhookEvent("co_1", "pay_1", WebhookEventType.CANCELLED, Money.krw(100), AT));

    service.handleWebhook(Map.of(), new byte[0]);

    verify(publisher)
        .publishEvent(
            new PaymentStatusChangedEvent(
                "co_1", "pay_1", PaymentStatusChangedEvent.Status.CANCELLED, Money.krw(100), AT));
  }

  @Test
  void 다루지_않는_웹훅은_알리지_않고_성공한다() {
    given(client.parseWebhook(any()))
        .willReturn(new WebhookEvent(null, null, WebhookEventType.UNKNOWN, null, AT));

    service.handleWebhook(Map.of(), new byte[0]);

    verify(publisher, never()).publishEvent(any(Object.class));
  }

  @Test
  void 받는_쪽이_던지면_그대로_올려_결제사가_다시_보내게_한다() {
    given(client.parseWebhook(any()))
        .willReturn(
            new WebhookEvent("co_1", "pay_1", WebhookEventType.CANCELLED, Money.krw(100), AT));
    willThrow(new IllegalStateException("busy")).given(publisher).publishEvent(any(Object.class));

    assertThatThrownBy(() -> service.handleWebhook(Map.of(), new byte[0]))
        .isInstanceOf(IllegalStateException.class);
  }
}
