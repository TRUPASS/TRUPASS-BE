package com.trupass.core.domain.passkey.controller;

import com.trupass.core.domain.passkey.dto.PasskeyReqDTO;
import com.trupass.core.domain.passkey.dto.PasskeyResDTO;
import com.trupass.core.domain.passkey.entity.enums.StepUpAction;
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

  public PasskeyController(PasskeyService passkeyService, StepUpService stepUpService) {
    this.passkeyService = passkeyService;
    this.stepUpService = stepUpService;
  }

  @GetMapping
  @Operation(
      summary = "내 패스키 목록",
      description =
          "등록한 패스키를 등록 순으로 준다. 없으면 빈 배열이다. createdAt 은 등록 시각, lastUsedAt 은 마지막으로 본인 재확인에 쓴 시각이고 쓴 적이 "
              + "없으면 null 이다. 낯선 패스키를 알아볼 수 있게 FE 는 두 값을 날짜 · 시각까지 보여 준다. backedUp 은 다른 기기와 동기화되는 "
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
          "startRegistration() 이 돌려준 값을 credential 에 그대로 담아 보낸다. 검증에 성공하면 패스키를 저장하고 목록 항목과 같은 모양으로 "
              + "돌려준다. 등록 시작에서 받은 challenge 는 한 번만 쓸 수 있다. 실패하면 등록 시작부터 다시 한다. challenge 가 없거나 "
              + "만료됐거나 다른 로그인 세션의 것이면 PASSKEY400_1, 검증에 실패하면(서명 · origin · 사용자 확인 없음 · 형식 오류 · 필드 누락) "
              + "PASSKEY400_2, 이미 등록한 패스키면 PASSKEY409_1, 10개를 넘으면 PASSKEY409_2 다. 본인 확인 저장소를 쓸 수 없으면 "
              + "PASSKEY503_1, 서버에 패스키 설정이 없으면 PASSKEY503_2 다. 이 요청에는 X-Step-Up-Token 이 필요 없다.")
  public ApiResponse<PasskeyResDTO.Item> verifyRegistration(
      @LoginUserId Long userId, @Valid @RequestBody PasskeyReqDTO.RegistrationVerify request) {
    return ApiResponse.of(
        GeneralSuccessCode.CREATED,
        passkeyService.verifyRegistration(userId, request.credential()));
  }

  @DeleteMapping("/{passkeyId}")
  @Operation(
      summary = "패스키 삭제",
      description =
          "패스키로 재확인(action PASSKEY_DELETE, targetId 는 passkeyId)해서 받은 X-Step-Up-Token 이 필요하다. 마지막 하나도 지울 수 "
              + "있다. 지운 패스키로 받아 둔 재확인 토큰은 그때부터 쓸 수 없다. 삭제를 승인할 수 있는 패스키에는 제약이 있고(등록한 지 72시간이 안 된 "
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
}
