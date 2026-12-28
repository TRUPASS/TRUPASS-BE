package com.trupass.core.domain.autopayment.controller;

import com.trupass.core.domain.autopayment.dto.PriceWatchReqDTO;
import com.trupass.core.domain.autopayment.dto.PriceWatchResDTO;
import com.trupass.core.domain.autopayment.service.PriceWatchService;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.service.StepUpService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.apiPayload.code.GeneralSuccessCode;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/price-watches")
@Tag(name = "price-watches")
public class PriceWatchController {
  private final PriceWatchService priceWatchService;
  private final StepUpService stepUpService;

  public PriceWatchController(PriceWatchService priceWatchService, StepUpService stepUpService) {
    this.priceWatchService = priceWatchService;
    this.stepUpService = stepUpService;
  }

  @PostMapping
  @Operation(
      summary = "조건부 자동 결제 걸기",
      description =
          "끝난 검색의 조건(도시 · 날짜 · 인원 · 시간대 · 리뷰 점수)으로 고른 간격(12 · 24시간)과 시간대(한국 시간)에 다시 검색하고, 항공 + 숙소 합계가 targetAmount 이하가 되면 메일로 "
              + "알린 뒤 고른 대기 시간(3~7분)이 지나면 등록된 카드로 결제한다. 한 사람에 하나만 걸 수 있다. 패스키 재확인이 필요하다: POST /step-up/options · "
              + "/step-up/verify (action = PRICE_WATCH_REGISTER, targetId = searchId)로 받은 토큰을 X-Step-Up-Token 헤더에 "
              + "싣는다. 이미 걸었으면 AUTOPAY409_3, 지금 가격이 이미 목표가 이하면 AUTOPAY422_1, 기한이 내일부터 30일 안 · 출발일 전날까지가 "
              + "아니면 AUTOPAY422_2, 결제 권한이 기한 전에 끝나면 AUTOPAY422_3, 목표가가 결제 권한의 한도를 넘으면 MANDATE422_2 · "
              + "MANDATE422_3, 끝나지 않은 검색이면 COMBINATION409_1, 이 기능이 생기기 전의 검색이면 SEARCH409_4. 결제 권한 · 카드 · 여행자 "
              + "오류는 자동 결제를 켤 때와 같다.")
  public ApiResponse<PriceWatchResDTO.PriceWatchInfo> register(
      @LoginUserId Long userId,
      @RequestHeader(name = StepUpService.HEADER, required = false) @Nullable String stepUpToken,
      @Valid @RequestBody PriceWatchReqDTO.Register request) {
    stepUpService.require(
        userId, StepUpAction.PRICE_WATCH_REGISTER, String.valueOf(request.searchId()), stepUpToken);
    return ApiResponse.of(GeneralSuccessCode.CREATED, priceWatchService.register(userId, request));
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
