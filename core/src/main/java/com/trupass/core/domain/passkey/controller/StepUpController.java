package com.trupass.core.domain.passkey.controller;

import com.trupass.core.domain.passkey.dto.StepUpReqDTO;
import com.trupass.core.domain.passkey.dto.StepUpResDTO;
import com.trupass.core.domain.passkey.service.StepUpService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/step-up")
@Tag(name = "step-up")
public class StepUpController {
  private final StepUpService stepUpService;

  public StepUpController(StepUpService stepUpService) {
    this.stepUpService = stepUpService;
  }

  @PostMapping("/options")
  @Operation(
      summary = "본인 재확인 시작",
      description =
          "민감 동작(회원 탈퇴 · 결제수단 등록 · 삭제 · 패스키 추가 · 삭제 · 결제 승인 · 예약 취소) 직전에 부른다. 브라우저의 패스키 확인창에 넘길 옵션을 준다. FE 는 "
              + "result.publicKey 를 startAuthentication({ optionsJSON }) 에 그대로 넘기고, 돌려받은 값을 expiresIn(초) 안에 "
              + "POST /step-up/verify 로 보낸다. targetId 는 PAYMENT_METHOD_DELETE 면 paymentMethodId, PASSKEY_DELETE 면 "
              + "passkeyId, CHECKOUT_APPROVE · BOOKING_CANCEL 이면 checkoutId, PRICE_WATCH_REGISTER 면 searchId 의 십진 문자열이고, 그 밖의 action 에서는 보내지 않는다. 이 규칙에 맞지 않으면 400 이다(COMMON400 / "
              + "COMMON400_1). allowCredentials 는 내 패스키 전부인데, PASSKEY_DELETE 면 그 삭제를 승인할 수 있는 패스키만 담는다. "
              + "등록한 패스키가 없으면 PASSKEY403_1(패스키 등록을 안내한다), PASSKEY_DELETE 의 대상이 없거나 남의 것이면 PASSKEY404_1, "
              + "본인 확인 저장소를 쓸 수 없으면 PASSKEY503_1, 서버에 패스키 설정이 없으면 PASSKEY503_2 다.")
  public ApiResponse<StepUpResDTO.Options> options(
      @LoginUserId Long userId, @Valid @RequestBody StepUpReqDTO.Options request) {
    return ApiResponse.onSuccess(
        stepUpService.options(userId, request.action(), request.targetId()));
  }

  @PostMapping("/verify")
  @Operation(
      summary = "본인 재확인 완료",
      description =
          "startAuthentication() 이 돌려준 값을 credential 에 그대로 담아 보낸다. 검증에 성공하면 재확인 토큰을 준다. FE 는 이 값을 민감 "
              + "요청의 X-Step-Up-Token 헤더에 넣는다. 토큰은 재확인을 시작할 때 고른 동작 · 대상과 지금 로그인 세션에 묶여 있고, "
              + "expiresIn(초) 안에 한 번만 쓸 수 있다. challenge 도 한 번만 쓸 수 있어 실패하면 재확인 시작부터 다시 한다. challenge 가 "
              + "없거나 만료됐거나 다른 로그인 세션의 것이면 PASSKEY400_1, 검증에 실패하면(서명 · origin · 사용자 확인 없음 · 모르는 패스키 · "
              + "형식 오류) PASSKEY400_2 다. PASSKEY_DELETE 에서 이 패스키로는 그 삭제를 승인할 수 없으면 PASSKEY403_5(토큰을 주지 "
              + "않는다), 그 사이 삭제 대상이 사라졌으면 PASSKEY404_1 이다. 본인 확인 저장소를 쓸 수 없으면 PASSKEY503_1, 서버에 패스키 "
              + "설정이 없으면 PASSKEY503_2 다.")
  public ApiResponse<StepUpResDTO.Token> verify(
      @LoginUserId Long userId, @Valid @RequestBody StepUpReqDTO.Verify request) {
    return ApiResponse.onSuccess(stepUpService.verify(userId, request.credential()));
  }
}
