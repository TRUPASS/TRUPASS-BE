package com.trupass.core.domain.checkout.controller;

import com.trupass.core.domain.checkout.dto.CheckoutReqDTO;
import com.trupass.core.domain.checkout.dto.CheckoutResDTO;
import com.trupass.core.domain.checkout.service.CheckoutCancellationService;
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
  private final CheckoutCancellationService checkoutCancellationService;

  public CheckoutController(
      CheckoutDraftService checkoutDraftService,
      CheckoutService checkoutService,
      CheckoutCancellationService checkoutCancellationService) {
    this.checkoutDraftService = checkoutDraftService;
    this.checkoutService = checkoutService;
    this.checkoutCancellationService = checkoutCancellationService;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      summary = "주문 만들기(승인 화면 준비)",
      description =
          "검색 버전에서 지금 고른 조합(GET /searches/{searchId}/versions/{versionNo}/combination)을 판매자별 항목(항공 · 숙소)으로 "
              + "바꾸고, 판매자 견적으로 금액을 확정하고, 결제 권한으로 허락받은 초안(DRAFT)을 201 COMMON201 로 돌려준다. 돈은 아직 "
              + "움직이지 않는다. 기다리던 자동 결제가 있으면(다른 검색이어도) 먼저 멈춘다. 견적이 검색 금액과 다르면 priceChanged = true 이고 항목마다 amount(견적)와 searchedAmount(검색)를 "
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
              + "끝날 때까지(COMPLETED · COMPENSATED · NEEDS_MANUAL_REVIEW) 다시 읽는다. 기다리던 자동 결제가 있으면 먼저 멈춘다. 승인 직전에 결제 권한을 다시 본다. 결제 "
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

  @GetMapping("/{checkoutId}/cancellation")
  @Operation(
      summary = "예약 취소 견적(환불 예상 금액)",
      description =
          "지금 취소하면 돌려받을 금액을 판매자에게 물어 돌려준다. 아무것도 바뀌지 않는다. 취소 확인 화면을 열 때 부르고, refundAmount 를 "
              + "보여 준 뒤 POST 로 그대로 보낸다. 항공과 숙소를 함께 취소하며 출발 전날(한국 날짜)까지 할 수 있다. 내 주문이 아니면 "
              + "CHECKOUT404_1, 완료된 주문이 아니면(취소하는 중 · 취소됨 포함) CHECKOUT409_1, 출발일이 됐으면 CHECKOUT409_7, 지금 "
              + "결제사 설정으로 환불할 수 없으면 CHECKOUT503_2, 판매자가 취소를 받지 않으면 MERCHANT422_1, 판매자 오류는 "
              + "MERCHANT502_1 · MERCHANT504_1.")
  public ApiResponse<CheckoutResDTO.CheckoutCancellationQuote> cancellationQuote(
      @LoginUserId Long userId, @PathVariable Long checkoutId) {
    return ApiResponse.onSuccess(checkoutCancellationService.quote(userId, checkoutId));
  }

  @PostMapping("/{checkoutId}/cancellation")
  @Operation(
      summary = "예약 취소",
      description =
          "항공과 숙소를 함께 취소하고 판매자가 돌려준 만큼 결제한 카드로 환불한다. 바로 CANCELLING 으로 돌아오고, GET "
              + "/checkouts/{checkoutId} 를 끝날 때까지 다시 읽는다(보통 몇 초, 판매자가 답하지 않으면 몇 분). 언제나 패스키 재확인(action = "
              + "BOOKING_CANCEL, targetId = checkoutId)이 필요하다. 토큰은 X-Step-Up-Token 헤더에 싣는다. refundAmount 는 "
              + "견적에서 본 금액이고, 지금 돌려받을 금액이 그보다 적으면 취소하지 않고 CHECKOUT409_8 을 준다(견적을 다시 받아 보여 준다. 이때 "
              + "토큰은 쓰지 않는다). 그 밖의 오류는 견적과 같고, 재확인 문제는 PASSKEY403_* 다.")
  public ApiResponse<CheckoutResDTO.CheckoutProgress> cancel(
      @LoginUserId Long userId,
      @PathVariable Long checkoutId,
      @Valid @RequestBody CheckoutReqDTO.CancelCheckout request,
      @RequestHeader(name = StepUpService.HEADER, required = false) @Nullable String stepUpToken) {
    return ApiResponse.onSuccess(
        checkoutCancellationService.cancel(
            userId, checkoutId, request.refundAmount(), stepUpToken));
  }

  @GetMapping("/{checkoutId}")
  @Operation(
      summary = "주문 조회(승인 전 초안 · 진행 상태)",
      description =
          "결제 진행 화면이 승인 뒤 다시 읽는다(1~2초 간격 권장). status 가 IN_PROGRESS · COMPENSATING 이면 진행 중, COMPLETED 면 "
              + "예약 완료, COMPENSATED 면 실패해 모두 되돌렸고(failureCode 에 원인), NEEDS_MANUAL_REVIEW 면 자동으로 되돌리지 못해 "
              + "운영자가 확인한다. steps 는 판매자별 단계(HOLD · COLLECT · PAY · CONFIRM)다. COMPLETED 뒤에도 결제가 결제사에서 "
              + "취소되면 NEEDS_MANUAL_REVIEW(failureCode = CHECKOUT409_6)로 바뀔 수 있으니, 예약 화면을 열 때 다시 읽는다. 예약을 취소하면 "
              + "CANCELLING 을 거쳐 CANCELLED 가 된다(cancellation 에 환불 금액). 판매자가 취소를 거절하면 COMPLETED 로 돌아오고 "
              + "cancellation.errorCode 가 남는다. 취소를 끝내지 못하면 NEEDS_MANUAL_REVIEW(failureCode = CHECKOUT500_3)다. "
              + "items 는 판매자별 항목(이름 · 금액)이고 steps 와 merchantId 로 맞춘다. 아직 승인 전(DRAFT)이면 draft 에 POST "
              + "/checkouts 의 응답과 같은 초안을 준다. 승인 화면을 새로고침하면 이것으로 다시 그린다. 견적이 만료됐거나(draft.expiresAt) 결제 "
              + "권한이 바뀐 초안도 주며, 그때는 승인이 거절된다. 승인한 뒤에는 draft 가 null 이다. AI 자동 결제로 승인된 주문이면 autoPaid 가 true 다. 내 주문이 아니면 CHECKOUT404_1.")
  public ApiResponse<CheckoutResDTO.CheckoutProgress> progress(
      @LoginUserId Long userId, @PathVariable Long checkoutId) {
    return ApiResponse.onSuccess(checkoutService.progress(userId, checkoutId));
  }
}
