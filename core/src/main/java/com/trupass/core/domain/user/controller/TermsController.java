package com.trupass.core.domain.user.controller;

import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/terms")
@Tag(name = "users")
public class TermsController {
  private final UserService userService;

  public TermsController(UserService userService) {
    this.userService = userService;
  }

  @GetMapping
  @Operation(
      summary = "약관 판",
      description =
          "회원 정보 입력 · 재동의 화면에 쓴다. 약관마다 필수 여부와 지금 판(version)을 준다. 판이 올라가면 이전 판에 동의한 회원은 "
              + "GET /users/me 의 agreements.outdated 에 그 약관이 실리고, 필수 약관이면 agreements.reconsentRequired 가 "
              + "true 가 된다. 다시 동의하려면 PUT /users/me/profile 로 그 약관을 true 로 보낸다(지금 판으로 기록된다). "
              + "Authorization: Bearer {accessToken} 필요.")
  public ApiResponse<List<UserResDTO.TermsInfo>> terms() {
    return ApiResponse.onSuccess(userService.currentTerms());
  }
}
