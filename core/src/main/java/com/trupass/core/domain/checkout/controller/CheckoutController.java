package com.trupass.core.domain.checkout.controller;

import com.trupass.core.domain.checkout.dto.CheckoutReqDTO;
import com.trupass.core.domain.checkout.dto.CheckoutResDTO;
import com.trupass.core.domain.checkout.service.CheckoutDraftService;
import com.trupass.core.domain.checkout.service.CheckoutService;
import com.trupass.core.domain.passkey.service.StepUpService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.apiPayload.code.GeneralSuccessCode;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/checkouts")
@Tag(name = "checkouts")
public class CheckoutController {
  private final CheckoutDraftService checkoutDraftService;
  private final CheckoutService checkoutService;

  public CheckoutController(
      CheckoutDraftService checkoutDraftService, CheckoutService checkoutService) {
    this.checkoutDraftService = checkoutDraftService;
    this.checkoutService = checkoutService;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      summary = "주문 만들기(승인 화면 준비)",
      description =
          "검색 버전에서 지금 고른 조합(GET /searches/{searchId}/versions/{versionNo}/combination)을 판매자별 항목(항공 · 숙소)으로 "
              + "바꾸고, 판매자 견적으로 금액을 확정하고, 결제 권한으로 허락받은 초안(DRAFT)을 201 COMMON201 로 돌려준다. 돈은 아직 "
              + "움직이지 않는다. 견적이 검색 금액과 다르면 priceChanged = true 이고 항목마다 amount(견적)와 searchedAmount(검색)를 "
              + "함께 보여 준다. expiresAt 까지 POST /checkouts/{checkoutId}/approve 로 승인해야 한다. passkeyRequired 가 true 면 "
              + "승인 전에 패스키 재확인(action = CHECKOUT_APPROVE, targetId = checkoutId)을 받는다. 여행자는 검색 인원과 같은 수를 "
              + "중복 없이 보내고, 모두 여권 정보가 있어야 한다. 칸이 틀리거나 동의하지 않았으면 COMMON400_1, 여행자 수가 다르면 "
              + "CHECKOUT400_2, 여권 없는 여행자가 있으면 CHECKOUT400_3, 해외 여행이 끝나는 날 전에 만료되는 여권이 있으면 "
              + "CHECKOUT400_4(입국일부터 6개월 안에 만료되면 막지 않고 travelers[].passportExpiresSoon = true 로 알린다), "
              + "내 여행자가 아니면 TRAVELER404_1, 조합이 없으면 "
              + "COMBINATION404_1, 유효한 결제 권한이 없으면 MANDATE404_2, 허용하지 않은 항목이면 MANDATE422_1, 1회 한도 초과 "
              + "MANDATE422_2, 월 한도 초과 MANDATE422_3, 판매자 오류는 MERCHANT*, 결제사가 결제 취소를 못 하는 설정이면 "
              + "CHECKOUT503_1.")
  public ApiResponse<CheckoutResDTO.CheckoutDraft> create(
      @LoginUserId Long userId, @Valid @RequestBody CheckoutReqDTO.CreateCheckout request) {
    return ApiResponse.of(GeneralSuccessCode.CREATED, checkoutDraftService.create(userId, request));
  }

  @PostMapping("/{checkoutId}/approve")
  @Operation(
      summary = "주문 승인",
      description =
          "초안을 승인하고 예약 · 결제를 뒤에서 시작한다. 바로 IN_PROGRESS 로 돌아오고, 결제 진행 화면은 GET /checkouts/{checkoutId} 를 "
              + "끝날 때까지(COMPLETED · COMPENSATED · NEEDS_MANUAL_REVIEW) 다시 읽는다. 승인 직전에 결제 권한을 다시 본다. 결제 "
              + "권한의 승인 방식이 결제마다 패스키면 POST /step-up/options · /step-up/verify(action = CHECKOUT_APPROVE, "
              + "targetId = checkoutId)로 받은 토큰을 X-Step-Up-Token 헤더에 싣는다(토큰은 확인하면서 쓰므로 승인이 실패해도 다시 "
              + "받아야 한다). 내 주문이 아니면 CHECKOUT404_1, 이미 승인했으면 CHECKOUT409_1, 견적이 만료됐으면 CHECKOUT409_4(주문을 "
              + "다시 만든다), 결제 권한이 바뀌었으면 CHECKOUT409_5, 진행 중인 다른 주문이 있으면 CHECKOUT409_3, 한도 초과는 "
              + "MANDATE422_2 · MANDATE422_3, 결제 권한이 없으면 MANDATE404_2, 재확인 문제는 PASSKEY403_*, 결제사가 결제 취소를 "
              + "못 하는 설정이면 CHECKOUT503_1.")
  public ApiResponse<CheckoutResDTO.CheckoutProgress> approve(
      @LoginUserId Long userId,
      @PathVariable Long checkoutId,
      @RequestHeader(name = StepUpService.HEADER, required = false) @Nullable String stepUpToken) {
    return ApiResponse.onSuccess(checkoutService.approve(userId, checkoutId, stepUpToken));
  }

  @GetMapping("/{checkoutId}")
  @Operation(
      summary = "주문 진행 상태",
      description =
          "결제 진행 화면이 승인 뒤 다시 읽는다(1~2초 간격 권장). status 가 IN_PROGRESS · COMPENSATING 이면 진행 중, COMPLETED 면 "
              + "예약 완료, COMPENSATED 면 실패해 모두 되돌렸고(failureCode 에 원인), NEEDS_MANUAL_REVIEW 면 자동으로 되돌리지 못해 "
              + "운영자가 확인한다. steps 는 판매자별 단계(HOLD · COLLECT · PAY · CONFIRM)다. COMPLETED 뒤에도 결제가 결제사에서 "
              + "취소되면 NEEDS_MANUAL_REVIEW(failureCode = CHECKOUT409_6)로 바뀔 수 있으니, 예약 화면을 열 때 다시 읽는다. 내 주문이 아니면 CHECKOUT404_1.")
  public ApiResponse<CheckoutResDTO.CheckoutProgress> progress(
      @LoginUserId Long userId, @PathVariable Long checkoutId) {
    return ApiResponse.onSuccess(checkoutService.progress(userId, checkoutId));
  }
}
