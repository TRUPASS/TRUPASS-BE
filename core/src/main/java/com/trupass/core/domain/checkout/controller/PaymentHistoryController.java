package com.trupass.core.domain.checkout.controller;

import com.trupass.core.domain.checkout.dto.PaymentHistoryResDTO;
import com.trupass.core.domain.checkout.service.PaymentHistoryService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/payments")
@Tag(name = "payments")
public class PaymentHistoryController {
  private final PaymentHistoryService paymentHistoryService;

  public PaymentHistoryController(PaymentHistoryService paymentHistoryService) {
    this.paymentHistoryService = paymentHistoryService;
  }

  @GetMapping
  @Operation(
      summary = "결제 내역",
      description =
          "내가 결제한 주문을 최근 순으로 size 건(기본 20, 1–50) 준다. 예약에 실패해 돌려준 결제와 취소한 예약도 나온다(내 여행에는 없을 수 있다). "
              + "결제하기 전에 끝난 주문은 나오지 않는다. 다음 쪽은 nextBefore 를 before 에 넣어 읽는다. size · before 가 범위를 벗어나면 "
              + "COMMON400_1.")
  public ApiResponse<PaymentHistoryResDTO.PaymentPage> list(
      @LoginUserId Long userId,
      @RequestParam(required = false) @Min(1) @Nullable Long before,
      @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
    return ApiResponse.onSuccess(paymentHistoryService.list(userId, before, size));
  }
}
