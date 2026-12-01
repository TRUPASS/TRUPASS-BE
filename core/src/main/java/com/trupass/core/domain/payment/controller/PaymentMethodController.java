package com.trupass.core.domain.payment.controller;

import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.dto.PaymentMethodResDTO;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.apiPayload.code.GeneralSuccessCode;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/payment-methods")
@Tag(name = "payment-methods")
public class PaymentMethodController {
  private final PaymentMethodService paymentMethodService;

  public PaymentMethodController(PaymentMethodService paymentMethodService) {
    this.paymentMethodService = paymentMethodService;
  }

  @GetMapping
  @Operation(
      summary = "결제수단 목록",
      description =
          "결제 권한 등록 화면의 [결제수단]과 [변경]에 쓴다. 등록한 카드를 최근 등록 순으로 주고, 삭제한 카드는 빠진다. 카드가 없으면 빈 배열이다. "
              + "customerKey 는 PG 카드 등록창을 열 때 넘기는 고객 키이고, POST /payment-methods 에 다시 보낸다. 처음 조회할 때 만들어지고 "
              + "이후에는 같은 값이다. 카드 번호는 끝 4자리만 주고 결제 토큰(billing key)은 주지 않는다. linkedToMandate 는 결제 권한 기능 "
              + "전까지 false 다.")
  public ApiResponse<PaymentMethodResDTO.PaymentMethods> list(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(paymentMethodService.list(userId));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      summary = "결제수단 등록",
      description =
          "PG 카드 등록창(빌링 인증)이 성공 주소로 돌려준 authKey 와, 등록창을 열 때 쓴 customerKey 를 보낸다. 서버가 결제 토큰(billing key)을 "
              + "발급받아 카드를 등록하고 201 COMMON201 을 돌려준다. 카드 번호와 결제 토큰은 응답에 없다. 등록만으로는 결제되지 않고, 결제 권한에 "
              + "묶어야 결제에 쓸 수 있다. customerKey 가 내 고객 키가 아니면 PAYMENT400_1, PG가 카드 등록을 거절하면 PAYMENT422_3, "
              + "PG 서버 오류는 PAYMENT502_1, PG 응답 시간 초과는 PAYMENT504_1. 개발 기간에는 Mock PG로 동작한다: authKey 가 fail_ 로 "
              + "시작하면 422, timeout_ 이면 504, error_ 면 502, check_ 면 체크카드로 등록되고, 같은 authKey 를 다시 보내면 422 다.")
  public ApiResponse<PaymentMethodResDTO.PaymentMethodInfo> register(
      @LoginUserId Long userId, @Valid @RequestBody PaymentMethodReqDTO.Register request) {
    return ApiResponse.of(
        GeneralSuccessCode.CREATED, paymentMethodService.register(userId, request));
  }
}
