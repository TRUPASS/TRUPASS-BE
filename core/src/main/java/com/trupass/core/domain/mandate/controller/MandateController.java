package com.trupass.core.domain.mandate.controller;

import com.trupass.core.domain.mandate.dto.MandateReqDTO;
import com.trupass.core.domain.mandate.dto.MandateResDTO;
import com.trupass.core.domain.mandate.service.MandateQueryService;
import com.trupass.core.domain.mandate.service.MandateRegisterService;
import com.trupass.core.domain.mandate.service.MandateRevokeService;
import com.trupass.core.domain.mandate.service.MandateSigningService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.apiPayload.code.GeneralSuccessCode;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/mandates")
@Tag(name = "mandates")
public class MandateController {
  private final MandateSigningService mandateSigningService;
  private final MandateRegisterService mandateRegisterService;
  private final MandateQueryService mandateQueryService;
  private final MandateRevokeService mandateRevokeService;

  public MandateController(
      MandateSigningService mandateSigningService,
      MandateRegisterService mandateRegisterService,
      MandateQueryService mandateQueryService,
      MandateRevokeService mandateRevokeService) {
    this.mandateSigningService = mandateSigningService;
    this.mandateRegisterService = mandateRegisterService;
    this.mandateQueryService = mandateQueryService;
    this.mandateRevokeService = mandateRevokeService;
  }

  @DeleteMapping("/{mandateId}")
  @Operation(
      summary = "결제 권한 폐기",
      description =
          "내 결제 권한을 폐기한다(status 를 REVOKED 로 바꾸고 revokedAt 기록). 폐기하면 카드와의 연결도 풀려 그 카드를 삭제할 수 "
              + "있다. 폐기한 뒤에는 새로 서명해 등록해야 결제할 수 있고, 이미 승인돼 진행 중인 결제에는 영향을 주지 않는다. 권한을 "
              + "바꾸려면 폐기하지 않고 새로 등록해도 된다(기존 권한은 자동 폐기). 권한을 줄이는 동작이라 패스키 재확인"
              + "(X-Step-Up-Token)은 받지 않는다. 없거나 남의 권한이면 MANDATE404_1, 이미 폐기했거나 유효기간(KST 마지막 날까지)이 "
              + "지난 권한이면 MANDATE409_1, 로그인하지 않았으면 401.")
  public ApiResponse<MandateResDTO.Revoked> revoke(
      @LoginUserId Long userId, @PathVariable Long mandateId) {
    return ApiResponse.onSuccess(mandateRevokeService.revoke(userId, mandateId));
  }

  @GetMapping("/me")
  @Operation(
      summary = "내 결제 권한 조회",
      description =
          "지금 유효한 결제 권한을 조회한다. 새 검색 화면의 [결제 권한] 상태(미등록 · 등록됨)와, [이 조합으로 결제] 뒤 권한 등록 "
              + "화면으로 보낼지 정할 때 쓴다. 유효한 권한이 있으면 registered 가 true 이고 mandate 는 결제 권한 등록 응답과 같은 "
              + "모양이다. 없으면(미등록 · 유효기간 지남 · 폐기) registered 가 false 이고 mandate 는 null 이다. 유효기간 "
              + "마지막 날(KST)까지 유효하다. monthlyUsedAmount 는 이번 달(KST)에 승인한 결제 금액의 합으로, 월 한도를 검사하는 "
              + "값과 같다(권한을 새로 등록해도 이어서 세고, 취소해 돌려준 돈은 뺀다). 로그인하지 않았으면 401.")
  public ApiResponse<MandateResDTO.Me> me(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(mandateQueryService.me(userId));
  }

  @GetMapping("/{mandateId}")
  @Operation(
      summary = "권한 증명서 조회",
      description =
          "내 결제 권한(권한 증명서) 한 건을 조회한다. 결제 확인 화면의 [권한 보기]와 결제 완료 화면의 승인 기록에서 쓴다. "
              + "폐기 · 만료된 권한도 조회된다(지난 주문의 승인 근거 확인용). status 는 조회 시점 기준이라 유효기간(KST 마지막 날까지)이 "
              + "지났으면 EXPIRED, 폐기했으면 REVOKED 이고 revokedAt 이 있다. 결제 권한 등록 응답과 같은 필드에 signedPayload"
              + "(서명한 원문)와 passkeyDeviceName 이 더해진다. 서명 값은 내려 주지 않는다. passkeyDeviceName 은 "
              + "서명에 쓴 패스키를 등록한 기기 이름이고 모르면 null 이다. 없거나 남의 권한이면 MANDATE404_1, 로그인하지 않았으면 401.")
  public ApiResponse<MandateResDTO.Certificate> certificate(
      @LoginUserId Long userId, @PathVariable Long mandateId) {
    return ApiResponse.onSuccess(mandateQueryService.certificate(userId, mandateId));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      summary = "결제 권한 등록",
      description =
          "POST /mandates/signing-options 로 받은 signingRequestId 와, 그 publicKey 로 startAuthentication() 이 "
              + "돌려준 결과(credential)를 그대로 보낸다. 서버가 패스키 서명을 검증하고, 서명 원문과 서명 값을 감사 보관소에 남긴 뒤 "
              + "결제 권한을 등록해 201 COMMON201 을 돌려준다. 이미 유효한 결제 권한이 있으면 그 권한은 REVOKED 가 되고(사용자마다 "
              + "ACTIVE 권한은 하나), 카드 연결도 새 권한의 카드로 바뀐다. 서명 요청은 한 번만 쓸 수 있다: 서명 준비와 같은 로그인 세션에서 "
              + "5분 안에 보내야 하고, 실패해도 다시 쓸 수 없으니 서명 준비부터 다시 한다. "
              + "필수 값 누락은 COMMON400_1, credential 형식이 틀리거나 서명을 확인하지 못하면(내 패스키가 아님, 다른 원문에 서명함 등) "
              + "MANDATE400_2, 서명 요청이 없으면(만료 · 이미 씀 · 새 요청으로 바뀜 · 다른 로그인 세션) MANDATE410_1, 서명 준비 뒤 "
              + "날짜가 바뀌어 유효기간 끝 날짜가 이미 지났으면 MANDATE400_1(기존 권한은 그대로다), 서명 준비 뒤에 "
              + "결제수단을 삭제했으면 PAYMENT404_2, 서명 원본 보관 실패는 MANDATE500_1, 서명 요청 저장소 장애는 MANDATE503_1. "
              + "로그인하지 않았으면 401. 서명 실패를 401 이 아닌 400 으로 주는 것은, 401 이면 토큰 갱신 뒤 재시도가 410 으로 바뀌어 "
              + "원인이 가려지기 때문이다.")
  public ApiResponse<MandateResDTO.Mandate> register(
      @LoginUserId Long userId, @Valid @RequestBody MandateReqDTO.Register request) {
    return ApiResponse.of(
        GeneralSuccessCode.CREATED, mandateRegisterService.register(userId, request));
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
