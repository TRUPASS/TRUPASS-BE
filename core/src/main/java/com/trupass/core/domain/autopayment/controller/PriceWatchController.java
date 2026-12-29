package com.trupass.core.domain.autopayment.controller;

import com.trupass.core.domain.autopayment.dto.PriceWatchReqDTO;
import com.trupass.core.domain.autopayment.dto.PriceWatchResDTO;
import com.trupass.core.domain.autopayment.service.PriceWatchRegisterService;
import com.trupass.core.domain.autopayment.service.PriceWatchService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.apiPayload.code.GeneralSuccessCode;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/price-watches")
@Tag(name = "price-watches")
public class PriceWatchController {
  private final PriceWatchService priceWatchService;
  private final PriceWatchRegisterService registerService;

  public PriceWatchController(
      PriceWatchService priceWatchService, PriceWatchRegisterService registerService) {
    this.priceWatchService = priceWatchService;
    this.registerService = registerService;
  }

  @PostMapping("/signing-options")
  @Operation(
      summary = "조건부 자동 결제 서명 준비",
      description =
          "끝난 검색의 조건(도시 · 날짜 · 인원 · 시간대 · 리뷰 점수)으로 고른 간격(12 · 24시간)과 시간대(한국 시간)에 다시 검색하고, 항공 + "
              + "숙소 합계가 targetAmount 이하가 되면 메일로 알린 뒤 고른 대기 시간(3~7분)이 지나면 등록된 카드로 결제한다. 이 조건 전체를 적은 "
              + "원문과 패스키 옵션을 돌려준다. publicKey 를 startAuthentication() 에 넘기고 5분 안에 POST /price-watches 를 "
              + "부른다. 저장하지 않는다. 이미 걸었으면 AUTOPAY409_3, 지금 가격이 이미 목표가 이하면 AUTOPAY422_1, 기한이 내일부터 30일 "
              + "안 · 출발일 전날까지가 아니면 AUTOPAY422_2, 결제 권한이 기한 전에 끝나면 AUTOPAY422_3, 검색 시각이 밤(23시~8시)에 "
              + "걸리는데 동의하지 않았으면 AUTOPAY422_4, 목표가가 결제 권한의 한도를 넘으면 MANDATE422_2 · MANDATE422_3, 끝나지 않은 "
              + "검색이면 COMBINATION409_1, 이 기능이 생기기 전의 검색이면 SEARCH409_4, 등록한 패스키가 없으면 PASSKEY403_1. 결제 "
              + "권한 · 카드 · 여행자 오류는 자동 결제를 켤 때와 같다.")
  public ApiResponse<PriceWatchResDTO.SigningOptions> signingOptions(
      @LoginUserId Long userId, @Valid @RequestBody PriceWatchReqDTO.Terms request) {
    return ApiResponse.onSuccess(registerService.prepare(userId, request));
  }

  @PostMapping
  @Operation(
      summary = "조건부 자동 결제 걸기",
      description =
          "서명 준비가 준 signingRequestId 와 패스키 서명(credential)을 보낸다. 서명한 조건을 그대로 저장한다. 조건을 바꾸려면 멈추고 다시 "
              + "건다. 서명을 확인하지 못하면 AUTOPAY400_1, 서명 요청이 없으면(만료 · 이미 씀 · 새 요청으로 바뀜 · 다른 로그인 세션) "
              + "AUTOPAY410_1, 서명 원본을 보관하지 못하면 MANDATE500_1. 서명한 뒤 바뀐 것이 있으면 서명 준비와 같은 오류를 준다.")
  public ApiResponse<PriceWatchResDTO.PriceWatchInfo> register(
      @LoginUserId Long userId, @Valid @RequestBody PriceWatchReqDTO.Register request) {
    return ApiResponse.of(GeneralSuccessCode.CREATED, registerService.register(userId, request));
  }

  @GetMapping
  @Operation(summary = "내 조건부 자동 결제", description = "최근에 건 것부터 20개. active 가 true 인 것은 많아야 하나다.")
  public ApiResponse<PriceWatchResDTO.PriceWatchList> list(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(priceWatchService.list(userId));
  }

  @PostMapping("/{priceWatchId}/cancel")
  @Operation(
      summary = "조건부 자동 결제 멈추기",
      description =
          "본문은 없다. 이미 끝났으면 바꾸지 않고 그대로 준다. 목표가에 닿아 결제를 기다리는 중이면 자동 결제도 함께 멈춘다. 없거나 내 것이 아니면 AUTOPAY404_3, "
              + "결제를 시작했으면 AUTOPAY409_2.")
  public ApiResponse<PriceWatchResDTO.PriceWatchInfo> cancel(
      @LoginUserId Long userId, @PathVariable Long priceWatchId) {
    return ApiResponse.onSuccess(priceWatchService.cancel(userId, priceWatchId));
  }
}
