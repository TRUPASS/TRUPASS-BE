package com.trupass.core.domain.payment.controller;

import com.trupass.core.domain.payment.service.PaymentService;
import com.trupass.core.global.apiPayload.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * PG 웹훅 수신. 로컬에서는 ngrok/Cloudflare Tunnel로 공인 URL을 만들어 PG 콘솔에 등록한다(README 참고). 원문 바이트를 그대로 service에
 * 넘기고, 확인은 client가 한다.
 */
@RestController
@RequestMapping("/webhooks")
@Tag(name = "webhooks")
public class PaymentWebhookController {
  private final PaymentService paymentService;

  public PaymentWebhookController(PaymentService paymentService) {
    this.paymentService = paymentService;
  }

  @PostMapping("/payments")
  @Operation(
      summary = "결제 웹훅 수신",
      description =
          "토스페이먼츠가 부른다(FE는 쓰지 않는다). 본문은 신호로만 쓰고 결제 상태는 토스에 다시 조회해 정한다. 다루지 않는 이벤트는 200으로 "
              + "받아 넘긴다. 주문이 진행 중이면 CHECKOUT409_1 로 답해 토스가 나중에 다시 보내게 한다. Mock PG 설정이면 501(COMMON501).")
  public ApiResponse<Void> receivePaymentWebhook(
      @RequestHeader HttpHeaders headers, @RequestBody byte[] body) {
    Map<String, List<String>> rawHeaders = new LinkedHashMap<>();
    headers.forEach(rawHeaders::put);
    paymentService.handleWebhook(rawHeaders, body);
    return ApiResponse.onSuccess(null);
  }
}
