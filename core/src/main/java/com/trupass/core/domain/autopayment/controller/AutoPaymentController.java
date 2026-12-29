package com.trupass.core.domain.autopayment.controller;

import com.trupass.core.domain.autopayment.dto.AutoPaymentReqDTO;
import com.trupass.core.domain.autopayment.dto.AutoPaymentResDTO;
import com.trupass.core.domain.autopayment.service.AutoPaymentCancelService;
import com.trupass.core.domain.autopayment.service.AutoPaymentQueryService;
import com.trupass.core.domain.autopayment.service.AutoPaymentRegisterService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "auto-payments")
public class AutoPaymentController {
  private final AutoPaymentRegisterService registerService;
  private final AutoPaymentQueryService queryService;
  private final AutoPaymentCancelService cancelService;

  public AutoPaymentController(
      AutoPaymentRegisterService registerService,
      AutoPaymentQueryService queryService,
      AutoPaymentCancelService cancelService) {
    this.registerService = registerService;
    this.queryService = queryService;
    this.cancelService = cancelService;
  }

  @GetMapping("/auto-payments/me")
  @Operation(
      summary = "내 자동 결제(켤 수 있는지 · 기다리는 것)",
      description =
          "새 검색 화면의 자동 결제 스위치와, 내 여행 · 알림 화면의 기다리는 자동 결제에 쓴다. available 이 false 면 스위치를 숨긴다. blocked 는 "
              + "지금 켜면 POST /auto-payments/signing-options 가 돌려줄 오류다(AUTOPAY503_1 · AUTOPAY409_1 · MANDATE404_2 · MANDATE409_2 · "
              + "MANDATE422_1 · PAYMENT404_2 · CHECKOUT503_1). 여행자 문제는 여기서 보지 않는다. pending 은 기다리거나 결제하는 "
              + "중인 자동 결제이고 한 사람에 하나뿐이다.")
  public ApiResponse<AutoPaymentResDTO.MyAutoPayment> mine(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(queryService.mine(userId));
  }

  @PostMapping("/auto-payments/signing-options")
  @Operation(
      summary = "자동 결제 켜기 1 · 서명 준비",
      description =
          "검색하면서 자동 결제를 켤 조건(문장 3개 · 여행자 · 기다리는 시간)을 보내면 서명할 원문과 패스키 옵션을 준다. 응답의 terms 를 "
              + "화면에 보여 주고 publicKey 를 startAuthentication() 에 넘긴 뒤, 결과를 POST /searches 의 autoPayment 에 "
              + "넣는다. 5분 안에 같은 로그인 세션에서 한 번만 쓸 수 있고, 다시 부르면 앞의 요청은 쓸 수 없다. 조건을 하나라도 바꾸면 다시 준비한다. "
              + "최대 금액은 받지 않고 결제 권한의 1회 한도를 terms.maxAmount 로 준다. "
              + "켤 수 없으면 서명받기 전에 거절한다: 칸이 틀리거나 동의하지 않았으면 COMMON400_1, 자동 결제를 열지 않았으면 AUTOPAY503_1, 이미 "
              + "기다리는 자동 결제가 있으면 AUTOPAY409_1, 유효한 결제 권한이 없으면 MANDATE404_2, 권한의 승인 방식이 AUTO_AFTER_NOTICE 가 "
              + "아니면 MANDATE409_2, 항공 · 숙소를 허용하지 않은 권한이면 MANDATE422_1, "
              + "카드를 쓸 수 없으면 PAYMENT404_2, 내 여행자가 아니면 TRAVELER404_1, 여권 정보가 없는 여행자가 있으면 "
              + "CHECKOUT400_3, 결제사가 결제 취소를 못 하는 설정이면 CHECKOUT503_1, 패스키가 없으면 PASSKEY403_1, 서명 요청 저장소를 쓸 수 "
              + "없으면 AUTOPAY503_2.")
  public ApiResponse<AutoPaymentResDTO.SigningOptions> signingOptions(
      @LoginUserId Long userId, @Valid @RequestBody AutoPaymentReqDTO.Terms request) {
    return ApiResponse.onSuccess(registerService.prepare(userId, request));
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

  @PostMapping("/auto-payments/{autoPaymentId}/cancel")
  @Operation(
      summary = "자동 결제 멈추기",
      description =
          "본문은 없다. 응답은 상태 조회와 같은 모양이다. PREPARING · SCHEDULED 면 CANCELLED 로 바꾼다. 검색하는 중에 멈춰도 검색은 계속된다. 이미 "
              + "CANCELLED · SKIPPED 면 바꾸지 않고 그대로 준다. 없거나 내 것이 아니면 AUTOPAY404_1, 결제를 시작했으면(PAYING · COMPLETED "
              + "· FAILED) AUTOPAY409_2.")
  public ApiResponse<AutoPaymentResDTO.AutoPaymentState> cancel(
      @LoginUserId Long userId, @PathVariable Long autoPaymentId) {
    return ApiResponse.onSuccess(cancelService.cancel(userId, autoPaymentId));
  }

  @PostMapping("/auto-payments/cancel-by-token")
  @SecurityRequirements
  @Operation(
      summary = "메일 링크로 자동 결제 멈추기(로그인 없이)",
      description =
          "Authorization 헤더 없이 부른다. 조합 안내 메일의 링크({프론트 주소}/auto-payment/stop#token=…)를 연 화면에서, 사용자가 버튼을 눌렀을 때만 "
              + "보낸다. 여는 것만으로는 멈추지 않는다. 이미 멈췄거나 결제하지 않고 끝났으면 그 상태를 준다. 토큰이 비었거나 너무 길면 COMMON400_1, "
              + "쓸 수 없는 링크면 AUTOPAY404_2, 결제를 시작했으면 AUTOPAY409_2.")
  public ApiResponse<AutoPaymentResDTO.CancelledByToken> cancelByToken(
      @Valid @RequestBody AutoPaymentReqDTO.CancelByToken request) {
    return ApiResponse.onSuccess(cancelService.cancelByToken(request.token()));
  }
}
