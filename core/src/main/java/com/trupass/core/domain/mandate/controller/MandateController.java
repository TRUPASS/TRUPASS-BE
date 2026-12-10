package com.trupass.core.domain.mandate.controller;

import com.trupass.core.domain.mandate.dto.MandateReqDTO;
import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.service.MandateSigningService;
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
@RequestMapping("/mandates")
@Tag(name = "mandates")
public class MandateController {
  private final MandateSigningService mandateSigningService;

  public MandateController(MandateSigningService mandateSigningService) {
    this.mandateSigningService = mandateSigningService;
  }

  @PostMapping("/signing-options")
  @Operation(
      summary = "결제 권한 서명 준비",
      description =
          "결제 권한 등록 화면에서 [패스키로 서명하기]를 누르면 부른다. 고른 결제수단 · 한도 · 허용 항목 · 유효기간 · 승인 방식으로 "
              + "권한 증명서(document)와 서명 원문(signedPayload)을 만들고, 원문의 SHA-256을 challenge로 넣은 패스키 서명 옵션"
              + "(publicKey)을 돌려준다. publicKey 는 step-up 옵션과 같은 모양(JSON, challenge · "
              + "allowCredentials[].id 는 base64url 문자열)이라 FE 는 startAuthentication({ optionsJSON: publicKey }) 에 "
              + "그대로 넘긴다. navigator.credentials.get 을 직접 부르려면 이 값들을 ArrayBuffer 로 바꿔야 한다. "
              + "이 단계에서는 아무것도 DB에 저장하지 않는다. 서명 요청은 지금 로그인 세션에 묶여 서버에 5분(expiresAt) 동안 남고, "
              + "다시 부르면 이전 요청은 새 요청으로 바뀐다. 서명 결과는 POST /mandates 에 signingRequestId 와 함께 보낸다. "
              + "termType 이 SIX_MONTHS · ONE_YEAR 면 validUntil 을 보내지 않고, CUSTOM 이면 validUntil 이 필요하다. "
              + "유효기간은 오늘(KST)부터 시작한다. 입력 형식 오류(필수 값 누락, 0 이하 한도, 월 한도 < 1회 한도, 허용 항목 없음, "
              + "validUntil 과 termType 불일치)는 COMMON400_1, CUSTOM 의 validUntil 이 오늘 이전이거나 1년을 넘으면 "
              + "MANDATE400_1, 내 결제수단이 아니거나 삭제한 카드면 PAYMENT404_2, 등록한 패스키가 없으면 PASSKEY403_1, "
              + "서버의 패스키 설정 누락은 PASSKEY503_2, 서명 요청 저장소 장애는 MANDATE503_1. 로그인하지 않았으면 401.")
  public ApiResponse<MandateResDTO.SigningOptions> signingOptions(
      @LoginUserId Long userId, @Valid @RequestBody MandateReqDTO.SigningOptions request) {
    return ApiResponse.onSuccess(mandateSigningService.prepare(userId, request));
  }
}
