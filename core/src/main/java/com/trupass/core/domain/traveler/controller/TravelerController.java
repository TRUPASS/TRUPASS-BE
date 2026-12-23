package com.trupass.core.domain.traveler.controller;

import com.trupass.core.domain.traveler.dto.TravelerReqDTO;
import com.trupass.core.domain.traveler.dto.TravelerResDTO;
import com.trupass.core.domain.traveler.service.TravelerService;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/travelers")
@Tag(name = "travelers")
public class TravelerController {
  private final TravelerService travelerService;

  public TravelerController(TravelerService travelerService) {
    this.travelerService = travelerService;
  }

  @GetMapping
  @Operation(
      summary = "여행자 목록",
      description =
          "결제 확인 화면의 [탑승객 · 투숙객]에 쓴다. 등록한 여행자를 본인 먼저, 나머지는 등록 순으로 준다. 없으면 빈 배열이다. "
              + "여권번호는 끝 4자리만 보이고(passport.numberMasked), 여권을 등록하지 않았으면 passport 가 null 이다. "
              + "maxCount 는 등록할 수 있는 최대 인원이다.")
  public ApiResponse<TravelerResDTO.Travelers> list(@LoginUserId Long userId) {
    return ApiResponse.onSuccess(travelerService.list(userId));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      summary = "여행자 등록",
      description =
          "탑승객 · 투숙객을 등록하고 201 COMMON201 을 돌려준다. 영문 이름은 여권에 적힌 대로 보내고(대문자로 바꿔 저장한다), 여권 정보는 "
              + "선택이다(나중에 PUT /travelers/{travelerId}/passport 로 넣는다). 여권번호는 암호화해 저장하고 응답에는 끝 4자리만 "
              + "보인다. 칸이 틀리면 COMMON400_1, 생년월일이 1900-01-01보다 앞이거나 오늘보다 뒤면 TRAVELER400_1, 여권 만료일이 "
              + "오늘보다 앞이면 TRAVELER400_2, 이미 본인이 있는데 self = true 로 보내면 TRAVELER409_1, 최대 인원(maxCount)을 "
              + "채웠으면 TRAVELER409_2. 탈퇴한 회원은 USER401_1.")
  public ApiResponse<TravelerResDTO.TravelerInfo> create(
      @LoginUserId Long userId, @Valid @RequestBody TravelerReqDTO.CreateTraveler request) {
    return ApiResponse.of(GeneralSuccessCode.CREATED, travelerService.create(userId, request));
  }

  @PutMapping("/{travelerId}")
  @Operation(
      summary = "여행자 기본 정보 수정",
      description =
          "본인 여부 · 한글 이름 · 영문 이름 · 생년월일 · 성별 · 국적을 전체 다시 보낸다. 여권 정보는 바뀌지 않는다(여권은 "
              + "PUT · DELETE /travelers/{travelerId}/passport). 없거나 내 여행자가 아니면 TRAVELER404_1, 칸이 틀리면 "
              + "COMMON400_1, 생년월일이 범위 밖이면 TRAVELER400_1, 다른 여행자가 이미 본인인데 self = true 로 보내면 "
              + "TRAVELER409_1(본인을 바꾸려면 기존 본인을 먼저 self = false 로 고친다).")
  public ApiResponse<TravelerResDTO.TravelerInfo> update(
      @LoginUserId Long userId,
      @PathVariable Long travelerId,
      @Valid @RequestBody TravelerReqDTO.UpdateTraveler request) {
    return ApiResponse.onSuccess(travelerService.update(userId, travelerId, request));
  }

  @PutMapping("/{travelerId}/passport")
  @Operation(
      summary = "여권 정보 등록 · 변경",
      description =
          "여권번호 · 만료일 · 발급 국가를 넣거나 바꾼다. 응답은 여행자 전체이고 여권번호는 끝 4자리만 보인다. 등록한 번호는 다시 "
              + "내려주지 않으므로, 수정 화면에서 번호를 바꾸지 않았으면 이 요청을 보내지 않는다. 없거나 내 여행자가 아니면 "
              + "TRAVELER404_1, 칸이 틀리면 COMMON400_1, 만료일이 오늘보다 앞이면 TRAVELER400_2.")
  public ApiResponse<TravelerResDTO.TravelerInfo> updatePassport(
      @LoginUserId Long userId,
      @PathVariable Long travelerId,
      @Valid @RequestBody TravelerReqDTO.TravelerPassport request) {
    return ApiResponse.onSuccess(travelerService.updatePassport(userId, travelerId, request));
  }

  @DeleteMapping("/{travelerId}/passport")
  @Operation(
      summary = "여권 정보 삭제",
      description = "여권 정보를 지우고 여행자 전체를 돌려준다. 이미 없어도 성공한다. 없거나 내 여행자가 아니면 TRAVELER404_1.")
  public ApiResponse<TravelerResDTO.TravelerInfo> deletePassport(
      @LoginUserId Long userId, @PathVariable Long travelerId) {
    return ApiResponse.onSuccess(travelerService.deletePassport(userId, travelerId));
  }

  @DeleteMapping("/{travelerId}")
  @Operation(
      summary = "여행자 삭제",
      description =
          "여행자를 지운다. 성공하면 200 COMMON200 이고 result 는 없다. 지난 주문은 예약할 때의 값을 따로 갖고 있어 영향이 없다. "
              + "없거나 내 여행자가 아니면 TRAVELER404_1.")
  public ApiResponse<Void> delete(@LoginUserId Long userId, @PathVariable Long travelerId) {
    travelerService.delete(userId, travelerId);
    return ApiResponse.onSuccess(null);
  }
}
