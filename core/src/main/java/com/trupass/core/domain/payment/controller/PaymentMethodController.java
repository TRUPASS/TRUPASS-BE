package com.trupass.core.domain.payment.controller;

import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.service.StepUpService;
import com.trupass.core.domain.payment.dto.PaymentMethodReqDTO;
import com.trupass.core.domain.payment.dto.PaymentMethodResDTO;
import com.trupass.core.domain.payment.service.PaymentMethodService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.apiPayload.code.GeneralSuccessCode;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/payment-methods")
@Tag(name = "payment-methods")
public class PaymentMethodController {
  private final PaymentMethodService paymentMethodService;
  private final StepUpService stepUpService;

  public PaymentMethodController(
      PaymentMethodService paymentMethodService, StepUpService stepUpService) {
    this.paymentMethodService = paymentMethodService;
    this.stepUpService = stepUpService;
  }

  @GetMapping
  @Operation(
      summary = "결제수단 목록",
      description =
          "결제 권한 등록 화면의 [결제수단]과 [변경]에 쓴다. 등록한 카드를 최근 등록 순으로 주고, 삭제한 카드는 빠진다. 카드가 없으면 빈 배열이다. "
              + "customerKey 는 PG 카드 등록창을 열 때 넘기는 고객 키이고, POST /payment-methods 에 다시 보낸다. 처음 조회할 때 만들어지고 "
              + "이후에는 같은 값이다. 카드 번호는 끝 4자리만 주고 결제 토큰(billing key)은 주지 않는다. linkedToMandate 는 유효한 결제 권한에 "
              + "묶여 있으면 true 다(유효기간이 지난 권한은 묶이지 않은 것으로 본다). 묶인 카드는 삭제할 수 없다.")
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
              + "시작하면 422, timeout_ 이면 504, error_ 면 502, check_ 면 체크카드로 등록되고, 같은 authKey 를 다시 보내면 422 다. "
              + "패스키 재확인이 필요하다: POST /step-up/options · /step-up/verify (action = PAYMENT_METHOD_REGISTER)로 받은 "
              + "토큰을 X-Step-Up-Token 헤더에 싣는다. 재확인은 PG 카드 등록창을 열기 전이 아니라 이 요청 직전에 한다(토큰 수명 5분, 한 번만 "
              + "쓸 수 있다). 등록한 패스키가 없으면 PASSKEY403_1, 헤더가 없으면 PASSKEY403_2, 토큰이 없거나 만료됐거나 이미 썼거나 다른 "
              + "동작의 것이면 PASSKEY403_3, 재확인 저장소 장애는 PASSKEY503_1, 서버의 패스키 설정 누락은 PASSKEY503_2. 재확인에서 "
              + "거절되면 PG는 부르지 않는다.")
  public ApiResponse<PaymentMethodResDTO.PaymentMethodInfo> register(
      @LoginUserId Long userId,
      @RequestHeader(name = StepUpService.HEADER, required = false) @Nullable String stepUpToken,
      @Valid @RequestBody PaymentMethodReqDTO.Register request) {
    stepUpService.require(userId, StepUpAction.PAYMENT_METHOD_REGISTER, null, stepUpToken);
    return ApiResponse.of(
        GeneralSuccessCode.CREATED, paymentMethodService.register(userId, request));
  }

  @DeleteMapping("/{paymentMethodId}")
  @Operation(
      summary = "결제수단 삭제",
      description =
          "등록한 카드를 삭제한다. PG 결제 토큰(billing key)을 폐기한 뒤 DELETED 로 바꾸고, 목록에서 빠진다. 성공하면 200 COMMON200 이고 "
              + "result 는 없다. 없는 결제수단이거나 내 것이 아니거나 이미 삭제한 카드면 PAYMENT404_2. PG 서버 오류는 PAYMENT502_1, "
              + "PG 응답 시간 초과는 PAYMENT504_1 이고 이때 카드는 그대로 남아 다시 시도할 수 있다. "
              + "유효한 결제 권한에 묶인 카드(linkedToMandate = true)는 PAYMENT409_1 이고 PG는 부르지 않는다. 결제 권한을 먼저 "
              + "폐기하거나 다른 카드로 새 권한을 등록하면 삭제할 수 있다. "
              + "패스키 재확인이 필요하다: POST /step-up/options · /step-up/verify (action = PAYMENT_METHOD_DELETE, "
              + "targetId = 지울 paymentMethodId)로 받은 토큰을 X-Step-Up-Token 헤더에 싣는다. 등록한 패스키가 없으면 "
              + "PASSKEY403_1, 헤더가 없으면 PASSKEY403_2, 토큰이 없거나 만료됐거나 이미 썼거나 다른 동작 · 다른 카드의 것이면 "
              + "PASSKEY403_3, 재확인 저장소 장애는 PASSKEY503_1, 서버의 패스키 설정 누락은 PASSKEY503_2.")
  public ApiResponse<Void> delete(
      @LoginUserId Long userId,
      @PathVariable Long paymentMethodId,
      @RequestHeader(name = StepUpService.HEADER, required = false) @Nullable String stepUpToken) {
    stepUpService.require(
        userId, StepUpAction.PAYMENT_METHOD_DELETE, String.valueOf(paymentMethodId), stepUpToken);
    paymentMethodService.delete(userId, paymentMethodId);
    return ApiResponse.onSuccess(null);
  }
}
