package com.trupass.core.domain.place.controller;

import com.trupass.core.domain.place.dto.PlaceReqDTO;
import com.trupass.core.domain.place.dto.PlaceResDTO;
import com.trupass.core.domain.place.service.PlaceSearchService;
import com.trupass.core.global.apiPayload.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로컬 확인용. 장소 DB + 웹 근거 + AI 선정 + 표시 전용 후기를 한 번에 돌려준다. {@code engine}을 바꿔 가며 SearXNG·Tavily·Exa를 같은
 * 입력으로 비교하고, {@code llm}으로 AI 선정과 점수 순을 비교한다. 저장하지 않는다.
 *
 * <p>FE가 부르는 공개 API는 {@link PlaceRecommendationController}다(검색 결과에서 고른 숙소 기준, 저장).
 */
@Profile("local")
@RestController
@RequestMapping("/internal/dev")
@Tag(name = "dev-place", description = "로컬 확인용: 숙소 주변 장소 + 웹 근거 + 후기")
public class DevPlaceSearchController {
  private final PlaceSearchService service;

  public DevPlaceSearchController(PlaceSearchService service) {
    this.service = service;
  }

  @PostMapping("/place-search")
  @Operation(
      summary = "숙소 주변 장소 찾기 (로컬 확인용)",
      description =
          "Overture 장소 DB에서 묶음별 후보를 읽고, 웹 근거(engine)에 이름이 나온 곳과 요청 낱말에 맞는 곳을 앞으로 올린다. "
              + "묶음별 상위 후보를 agent(LLM)에 보내 고르게 하고(llm=false면 점수 순), 고른 장소마다 표시 전용 후기(카카오 블로그)를 "
              + "붙이고, 썸네일이 없으면 원문 og:image로 채운다. 저장하지 않는다.")
  public ApiResponse<PlaceResDTO.DevSearch> search(
      @Valid @RequestBody PlaceReqDTO.DevSearch request) {
    return ApiResponse.onSuccess(service.search(request));
  }
}
