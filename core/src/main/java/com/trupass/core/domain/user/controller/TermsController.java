package com.trupass.core.domain.user.controller;

import com.trupass.core.domain.user.dto.UserResDTO;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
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
  @SecurityRequirements
  @Operation(
      summary = "약관 판",
      description =
          "회원 정보 입력 · 재동의 화면과 푸터에 쓴다. 약관마다 제목 · 필수 여부 · 지금 판(version)을 준다. 약관 본문은 FE가 "
              + "갖고 있다. 판이 올라가면 이전 판에 동의한 회원은 "
              + "GET /users/me 의 agreements.outdated 에 그 약관이 실리고, 필수 약관이면 agreements.reconsentRequired 가 "
              + "true 가 된다. 다시 동의하려면 PUT /users/me/profile 로 그 약관을 true 로 보낸다(지금 판으로 기록된다). "
              + "로그인하지 않아도 된다. 다만 만료되거나 잘못된 토큰을 함께 보내면 COMMON401_1 이다.")
  public ApiResponse<List<UserResDTO.TermsInfo>> terms() {
    return ApiResponse.onSuccess(userService.currentTerms());
  }
}
