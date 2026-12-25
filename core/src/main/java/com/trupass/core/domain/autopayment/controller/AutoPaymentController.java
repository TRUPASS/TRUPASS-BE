package com.trupass.core.domain.autopayment.controller;

import com.trupass.core.domain.autopayment.dto.AutoPaymentResDTO;
import com.trupass.core.domain.autopayment.service.AutoPaymentQueryService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "auto-payments")
public class AutoPaymentController {
  private final AutoPaymentQueryService queryService;

  public AutoPaymentController(AutoPaymentQueryService queryService) {
    this.queryService = queryService;
  }

  @GetMapping("/auto-payments/me")
  @Operation(
      summary = "내 자동 결제(켤 수 있는지 · 기다리는 것)",
      description =
          "새 검색 화면의 자동 결제 스위치와, 내 여행 · 알림 화면의 기다리는 자동 결제에 쓴다. available 이 false 면 스위치를 숨긴다. blocked 는 "
              + "지금 켜면 POST /searches 가 돌려줄 오류다(AUTOPAY503_1 · AUTOPAY409_1 · MANDATE404_2 · MANDATE409_2 · "
              + "MANDATE422_1 · PAYMENT404_2 · CHECKOUT503_1). 여행자 문제는 여기서 보지 않는다. pending 은 기다리거나 결제하는 "
              + "중인 자동 결제이고 한 사람에 하나뿐이다.")
  public ApiResponse<AutoPaymentResDTO.MyAutoPayment> mine(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(queryService.mine(userId));
  }

  @GetMapping("/searches/{searchId}/versions/{versionNo}/auto-payment")
  @Operation(
      summary = "검색의 자동 결제 상태",
      description =
          "자동 결제를 켜고 시작한 검색의 상태. 켜지 않은 검색이면 autoPayment 가 null 이다(오류가 아니다). PREPARING 이면 아직 시간을 세지 않고, "
              + "SCHEDULED 면 scheduledAt - serverTime 으로 남은 시간을 보여 준다. 0초가 돼도 화면은 결제를 요청하지 않고 상태만 다시 "
              + "읽는다. PAYING 부터는 GET /checkouts/{checkoutId} 를 읽는다. 내 검색이 아니면 SEARCH404_1, 없는 버전이면 SEARCH404_2.")
  public ApiResponse<AutoPaymentResDTO.AutoPaymentState> state(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.state(userId, searchId, versionNo));
  }
}
