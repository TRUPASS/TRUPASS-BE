package com.trupass.core.domain.place.controller;

import com.trupass.core.domain.place.dto.PlaceReqDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.service.PlaceMapInfoService;
import com.trupass.core.domain.place.service.PlaceRecommendationService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 숙소 위치와 추천 장소 화면. 검색 결과에서 고른 조합의 숙소 주변 장소를 추천한다. */
@RestController
@RequestMapping("/searches/{searchId}/versions/{versionNo}/places")
@Tag(name = "places", description = "숙소 위치와 추천 장소")
public class PlaceRecommendationController {
  private final PlaceRecommendationService service;
  private final PlaceMapInfoService mapInfoService;

  public PlaceRecommendationController(
      PlaceRecommendationService service, PlaceMapInfoService mapInfoService) {
    this.service = service;
    this.mapInfoService = mapInfoService;
  }

  @PostMapping
  @Operation(
      summary = "장소 추천 요청(수정 요청 포함)",
      description =
          "지금 고른 조합의 숙소 좌표 주변에서 요청 맞춤 · 많이 찾는 명소 · 주변 음식점 · 쇼핑을 고르고 저장한다. 웹 검색과 AI 선정을 거쳐 "
              + "10~30초 걸릴 수 있다. 장소 화면 아래 입력창의 수정 요청은 revisionRequest 로 보낸다. 앞서 보낸 수정 요청은 이어서 적용되고 "
              + "항공 · 숙소 선택은 그대로다. AI 선정이 실패하면 점수 순으로 고르고 selectedBy = RULE, notices 에 이유를 적는다. "
              + "없는 검색이면 SEARCH404_1, 조합이 없으면 COMBINATION404_1, 숙소 좌표가 없으면 PLACE422_2, "
              + "장소 데이터가 없는 도시면 PLACE422_1 · PLACE404_1, 하루 횟수를 넘으면 PLACE429_1.")
  public ApiResponse<PlaceResDTO.Recommendation> recommend(
      @LoginUserId Long userId,
      @PathVariable Long searchId,
      @PathVariable int versionNo,
      @Valid @RequestBody(required = false) PlaceReqDTO.Recommend request) {
    return ApiResponse.onSuccess(service.recommend(userId, searchId, versionNo, request));
  }

  @GetMapping
  @Operation(
      summary = "가장 최근 장소 추천",
      description =
          "이 검색 버전에서 마지막으로 만든 장소 추천을 준다. 아직 없으면 PLACE404_2(먼저 POST). 그 뒤 조합의 숙소를 바꿨으면 "
              + "hotel.current = false 다(다시 POST 하면 새 숙소 기준으로 찾는다). 표시 전용 후기는 하루가 지나면 다시 찾는다.")
  public ApiResponse<PlaceResDTO.Recommendation> latest(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(service.latest(userId, searchId, versionNo));
  }

  @GetMapping("/map-info")
  @Operation(
      summary = "추천 장소의 평점과 실제 도보 시간",
      description =
          "가장 최근 추천의 장소마다 Google Maps 평점과 실제 길로 걸어가는 시간을 준다. 유료이고 저장할 수 없는 값이라 추천 응답과 나눴다. 추천을 "
              + "화면에 띄운 뒤 한 번 부르고, 화면을 벗어나면 버린다(브라우저 저장소에도 두지 않는다). 값을 보여 주는 곳에는 attribution 을, 도보 시간을 "
              + "보여 주면 walkNotice 도 함께 보여야 하고, Google 지도가 아닌 지도와 같이 쓰지 않는다. 지도 서비스가 실패하거나 한도가 차도 200 이고 "
              + "못 찾은 값은 없다. 그때는 추천 응답의 어림값(도보 약 N분)을 그대로 쓴다. 추천이 없으면 PLACE404_2.")
  public ApiResponse<PlaceResDTO.MapInfo> mapInfo(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(mapInfoService.find(userId, searchId, versionNo));
  }
}
