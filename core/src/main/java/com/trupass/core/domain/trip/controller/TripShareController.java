package com.trupass.core.domain.trip.controller;

import com.trupass.core.domain.trip.dto.TripResDTO;
import com.trupass.core.domain.trip.service.TripShareService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "trips")
public class TripShareController {
  private final TripShareService tripShareService;

  public TripShareController(TripShareService tripShareService) {
    this.tripShareService = tripShareService;
  }

  @PostMapping("/trips/{tripId}/share")
  @Operation(
      summary = "일정 공유 링크 만들기",
      description =
          "링크를 아는 사람은 로그인하지 않고 일정을 본다. 화면 주소는 프론트가 token 으로 만든다. 여행마다 링크는 하나라, 이미 있으면 같은 token 을 "
              + "돌려준다. openUntil(한국 날짜, 여행이 끝나고 7일 뒤)까지 열린다. 공유하기 전에 무엇이 보이는지(항공편 · 숙소 · 날짜) 알려 준다. "
              + "내 여행에 없으면 TRIP404_1, 확정된 여행이 아니거나 끝난 지 7일이 지났으면 TRIP409_2.")
  public ApiResponse<TripResDTO.TripShareLink> create(
      @LoginUserId Long userId, @PathVariable Long tripId) {
    return ApiResponse.onSuccess(tripShareService.create(userId, tripId));
  }

  @GetMapping("/trips/{tripId}/share")
  @Operation(
      summary = "일정 공유 링크 보기",
      description = "지금 열려 있는 링크. 만들지 않았거나 닫혔으면 link 가 null 이다. 내 여행에 없으면 TRIP404_1.")
  public ApiResponse<TripResDTO.TripShareStatus> find(
      @LoginUserId Long userId, @PathVariable Long tripId) {
    return ApiResponse.onSuccess(tripShareService.find(userId, tripId));
  }

  @DeleteMapping("/trips/{tripId}/share")
  @Operation(
      summary = "일정 공유 끊기",
      description = "이미 보낸 링크가 바로 닫힌다. 다시 만들면 token 이 바뀐다. 링크가 없어도 성공이다. 내 여행에 없으면 TRIP404_1.")
  public ApiResponse<Void> revoke(@LoginUserId Long userId, @PathVariable Long tripId) {
    tripShareService.revoke(userId, tripId);
    return ApiResponse.onSuccess(null);
  }

  @GetMapping("/shared-trips/{token}")
  @SecurityRequirements
  @Operation(
      summary = "공유받은 일정 보기(로그인 없이)",
      description =
          "Authorization 헤더 없이 부른다. 항공편 · 숙소 · 날짜만 있고 여행자 이름 · 인원 · 예약번호 · 금액은 없다. 링크가 없거나, 주인이 끊었거나, "
              + "여행을 취소했거나, 기간이 지났으면 모두 TRIP404_2.")
  public ApiResponse<TripResDTO.SharedTrip> open(@PathVariable String token) {
    return ApiResponse.onSuccess(tripShareService.open(token));
  }
}
