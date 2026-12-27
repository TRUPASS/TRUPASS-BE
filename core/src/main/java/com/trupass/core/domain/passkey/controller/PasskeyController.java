package com.trupass.core.domain.passkey.controller;

import com.trupass.core.domain.passkey.dto.PasskeyReqDTO;
import com.trupass.core.domain.passkey.dto.PasskeyResDTO;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
import com.trupass.core.domain.passkey.service.PasskeyResetService;
import com.trupass.core.domain.passkey.service.PasskeyService;
import com.trupass.core.domain.passkey.service.StepUpService;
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
@RequestMapping("/passkeys")
@Tag(name = "passkeys")
public class PasskeyController {
  private final PasskeyService passkeyService;
  private final StepUpService stepUpService;
  private final PasskeyResetService passkeyResetService;

  public PasskeyController(
      PasskeyService passkeyService,
      StepUpService stepUpService,
      PasskeyResetService passkeyResetService) {
    this.passkeyService = passkeyService;
    this.stepUpService = stepUpService;
    this.passkeyResetService = passkeyResetService;
  }

  @GetMapping
  @Operation(
      summary = "내 패스키 목록",
      description =
          "등록한 패스키를 등록 순으로 준다. 없으면 빈 배열이다. createdAt 은 등록 시각, lastUsedAt 은 마지막으로 본인 재확인에 쓴 시각이고 쓴 적이 "
              + "없으면 null 이다. deviceName 은 등록한 기기 이름이고 모르면 null 이다. 낯선 패스키를 알아볼 수 있게 FE 는 두 시각을 날짜 · 시각까지 보여 준다. backedUp 은 다른 기기와 동기화되는 "
              + "패스키인지다. 공개키와 credential id 는 주지 않는다. 서버에 패스키 설정이 없어도(PASSKEY503_2 상태) 이 조회는 된다.")
  public ApiResponse<PasskeyResDTO.Passkeys> list(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(passkeyService.list(userId));
  }

  @PostMapping("/registration/options")
  @Operation(
      summary = "패스키 등록 시작",
      description =
          "브라우저의 패스키 등록창에 넘길 옵션을 준다. FE 는 result.publicKey 를 startRegistration({ optionsJSON }) 에 그대로 넘기고, "
              + "돌려받은 값을 expiresIn(초) 안에 POST /passkeys/registration/verify 로 보낸다. 본문은 없다. 패스키가 하나도 없으면 "
              + "방금(10분 이내) Google 로 로그인한 세션이어야 하고, 아니면 PASSKEY403_4 다(다시 로그인하게 한다. 이때 "
              + "X-Step-Up-Token 은 보지 않는다). 패스키가 이미 있으면 기존 패스키로 재확인(action PASSKEY_REGISTER)해서 받은 "
              + "X-Step-Up-Token 이 필요하다. 없으면 PASSKEY403_2, 만료됐거나 이미 썼거나 다른 동작의 것이면 PASSKEY403_3 이다. "
              + "패스키가 10개면 PASSKEY409_2, 본인 확인 저장소를 쓸 수 없으면 PASSKEY503_1, 서버에 패스키 설정이 없으면 PASSKEY503_2 다.")
  public ApiResponse<PasskeyResDTO.RegistrationOptions> registrationOptions(
      @LoginUserId Long userId,
      @RequestHeader(name = StepUpService.HEADER, required = false) @Nullable String stepUpToken) {
    return ApiResponse.onSuccess(passkeyService.registrationOptions(userId, stepUpToken));
  }

  @PostMapping("/registration/verify")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      summary = "패스키 등록 완료",
      description =
          "startRegistration() 이 돌려준 값을 credential 에 그대로 담아 보낸다. deviceName 에는 목록과 권한 증명서에 보여 줄 기기 이름을 "
              + "담는다(선택, 100자 이하. 넘거나 제어 문자가 있으면 COMMON400_1 이고 challenge 는 쓰지 않는다). 검증에 성공하면 패스키를 저장하고 목록 항목과 같은 모양으로 "
              + "돌려준다. 등록 시작에서 받은 challenge 는 한 번만 쓸 수 있다. 실패하면 등록 시작부터 다시 한다. challenge 가 없거나 "
              + "만료됐거나 다른 로그인 세션의 것이거나 그사이 패스키가 바뀌었으면 PASSKEY400_1, 검증에 실패하면(서명 · origin · 사용자 확인 없음 · "
              + "형식 오류 · 필드 누락) PASSKEY400_2, 이미 등록한 패스키면 PASSKEY409_1, 10개를 넘으면 PASSKEY409_2 다. 본인 확인 저장소를 쓸 수 "
              + "없으면 PASSKEY503_1, 서버에 패스키 설정이 없으면 PASSKEY503_2 다. 이 요청에는 X-Step-Up-Token 이 필요 없다. 패스키가 하나도 "
              + "없는데 예전 카드가 남아 있으면(마지막 패스키를 지운 회원) 카드와 결제 권한을 지운 뒤 등록하고 메일로 알린다. 결제사가 카드를 지우지 못하면 "
              + "PAYMENT502_1 · PAYMENT504_1 이고 등록되지 않는다. 등록 시작부터 다시 한다.")
  public ApiResponse<PasskeyResDTO.Item> verifyRegistration(
      @LoginUserId Long userId, @Valid @RequestBody PasskeyReqDTO.RegistrationVerify request) {
    return ApiResponse.of(
        GeneralSuccessCode.CREATED,
        passkeyService.verifyRegistration(userId, request.credential(), request.deviceName()));
  }

  @DeleteMapping("/{passkeyId}")
  @Operation(
      summary = "패스키 삭제",
      description =
          "패스키로 재확인(action PASSKEY_DELETE, targetId 는 passkeyId)해서 받은 X-Step-Up-Token 이 필요하다. 마지막 하나도 지울 수 "
              + "있다. 그 뒤 새 패스키를 등록하면 그때 남아 있는 카드와 결제 권한은 지워진다. 지운 패스키로 받아 둔 재확인 토큰은 그때부터 쓸 수 없다. 삭제를 승인할 수 있는 패스키에는 제약이 있고(등록한 지 72시간이 안 된 "
              + "패스키로는 먼저 등록한 패스키를 지울 수 없다) 그 제약은 재확인 단계에서 PASSKEY403_5 로 걸린다. 헤더가 없으면 "
              + "PASSKEY403_2(패스키가 하나도 없으면 PASSKEY403_1), 토큰이 만료됐거나 이미 썼거나 다른 동작 · 대상의 것이면 "
              + "PASSKEY403_3, 없거나 남의 패스키면 PASSKEY404_1 이다. 본인 확인 저장소를 쓸 수 없으면 PASSKEY503_1, 서버에 패스키 "
              + "설정이 없으면 PASSKEY503_2 다.")
  public ApiResponse<Void> delete(
      @LoginUserId Long userId,
      @PathVariable Long passkeyId,
      @RequestHeader(name = StepUpService.HEADER, required = false) @Nullable String stepUpToken) {
    stepUpService.require(
        userId, StepUpAction.PASSKEY_DELETE, String.valueOf(passkeyId), stepUpToken);
    passkeyService.delete(userId, passkeyId);
    return ApiResponse.onSuccess(null);
  }

  @GetMapping("/reset")
  @Operation(
      summary = "패스키 초기화 상태",
      description =
          "패스키를 모두 잃었을 때 쓰는 초기화 요청의 상태다. available 이 false 면 이 서버에서는 요청할 수 없으니 버튼을 숨긴다. status 는 NONE(요청 "
              + "없음) · WAITING(기다리는 중, availableAt 부터 가능) · READY(지금 초기화할 수 있다, expiresAt 까지)다.")
  public ApiResponse<PasskeyResDTO.Reset> resetState(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(passkeyResetService.state(userId));
  }

  @PostMapping("/reset")
  @Operation(
      summary = "패스키 초기화 요청",
      description =
          "방금(10분 이내) Google 로 로그인한 세션이어야 하고, 아니면 PASSKEY403_7 이다(다시 로그인하게 한다). 가입한 메일과 알림으로 알린 뒤 "
              + "72시간을 기다려야 초기화할 수 있다. 이미 요청해 두었으면 그것을 돌려준다. 등록한 패스키가 없으면 PASSKEY403_1, 하루 3번을 넘으면 "
              + "PASSKEY429_1, 메일을 보내지 못하면 PASSKEY503_4(요청은 남지 않는다), 이 서버에서 초기화를 열지 않았으면 PASSKEY503_3 이다.")
  public ApiResponse<PasskeyResDTO.Reset> requestReset(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(passkeyResetService.request(userId));
  }

  @DeleteMapping("/reset")
  @Operation(
      summary = "패스키 초기화 취소",
      description = "로그인만 되어 있으면 된다. 요청이 없어도 성공이다. 기다리는 동안 등록한 패스키로 한 번 인증해도 저절로 취소된다.")
  public ApiResponse<PasskeyResDTO.Reset> cancelReset(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(passkeyResetService.cancel(userId));
  }

  @PostMapping("/reset/complete")
  @Operation(
      summary = "패스키 초기화 끝내기",
      description =
          "상태가 READY 일 때 부른다. 방금(10분 이내) Google 로 로그인한 세션이어야 한다(아니면 PASSKEY403_7). 등록한 패스키와 카드를 모두 지우고 "
              + "결제 권한을 폐기한다. 끝나면 이어서 첫 패스키를 등록할 수 있다(POST /passkeys/registration/options). 요청이 없거나 기한이 지났으면 "
              + "PASSKEY404_2, 아직 기다려야 하면 PASSKEY409_3 이다. 결제사에서 카드를 지우지 못하면 결제 에러를 주고 패스키는 그대로 남는다. "
              + "그때는 다시 부르면 된다.")
  public ApiResponse<Void> completeReset(@LoginUserId Long userId) {
    passkeyResetService.complete(userId);
    return ApiResponse.onSuccess(null);
  }
}
