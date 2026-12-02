package com.trupass.core.domain.auth.controller;

import com.trupass.core.domain.auth.dto.AuthReqDTO;
import com.trupass.core.domain.auth.dto.AuthResDTO;
import com.trupass.core.domain.auth.service.AuthService;
import com.trupass.core.global.apiPayload.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 로그인·토큰. 이 경로들은 access token 없이 부른다. */
@RestController
@RequestMapping("/auth")
@Tag(name = "auth")
@SecurityRequirements
public class AuthController {
  private final AuthService authService;

  public AuthController(AuthService authService) {
    this.authService = authService;
  }

  @PostMapping("/google")
  @Operation(
      summary = "Google 로그인",
      description =
          "FE가 Google Identity Services로 받은 ID 토큰(credential)을 보내면 검증 후 Trupass 토큰을 발급한다. 처음이면 가입된다. "
              + "user.profileCompleted 가 false 면(처음 가입했거나 회원 정보 입력을 마치지 않고 나간 경우) "
              + "회원 정보 입력(PUT /users/me/profile)으로 보낸다.")
  public ApiResponse<AuthResDTO.Login> loginWithGoogle(
      @Valid @RequestBody AuthReqDTO.GoogleLogin request) {
    return ApiResponse.onSuccess(authService.loginWithGoogle(request));
  }

  @PostMapping("/refresh")
  @Operation(
      summary = "토큰 재발급",
      description =
          "refresh token은 한 번만 쓸 수 있고, 새 토큰 쌍을 돌려준다. "
              + "모르는 · 폐기된 · 이미 쓴 토큰이면 AUTH401_3이다. "
              + "미사용 만료(마지막 발급 뒤 재발급 없이 refreshTokenExpiresIn 경과)나 세션 절대 만료(로그인 뒤 "
              + "sessionExpiresIn 경과, 또는 60초 미만 남음)면 AUTH401_4이고 다시 로그인해야 한다. "
              + "재발급해도 세션 절대 만료 시각은 미뤄지지 않는다.")
  public ApiResponse<AuthResDTO.Tokens> refresh(@Valid @RequestBody AuthReqDTO.Refresh request) {
    return ApiResponse.onSuccess(authService.refresh(request));
  }

  @PostMapping("/logout")
  @Operation(
      summary = "로그아웃",
      description =
          "refresh token을 폐기하고, 이 사용자가 지금까지 발급받은 access token을 모두 막는다(COMMON401_1). "
              + "다른 기기도 401을 받고 자기 refresh token으로 재발급한다.")
  public ApiResponse<Void> logout(@Valid @RequestBody AuthReqDTO.Logout request) {
    authService.logout(request);
    return ApiResponse.onSuccess(null);
  }
}
