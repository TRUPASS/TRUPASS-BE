package com.trupass.core.domain.search.controller;

import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.service.SearchCombinationService;
import com.trupass.core.domain.search.service.SearchCommandService;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.global.apiPayload.ApiResponse;
import com.trupass.core.global.security.LoginUserId;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/searches")
@Tag(name = "searches")
public class SearchController {
  private static final String VERSION_PATH = "/{searchId}/versions/{versionNo}";

  private final SearchCommandService commandService;
  private final SearchQueryService queryService;
  private final SearchCombinationService combinationService;

  public SearchController(
      SearchCommandService commandService,
      SearchQueryService queryService,
      SearchCombinationService combinationService) {
    this.commandService = commandService;
    this.queryService = queryService;
    this.combinationService = combinationService;
  }

  @PostMapping
  @Operation(
      summary = "검색 시작",
      description =
          "새 검색 화면의 문장 3개로 검색을 시작한다. 검색은 서버 뒤에서 돌고 바로 searchId · versionNo 를 돌려준다. "
              + "진행 상태는 GET …/progress 로 폴링한다. 항공 문장은 비울 수 없고, 숙소 · 체험 문장은 빈 문자열로 보내도 된다. "
              + "이미 진행 중인 검색이 있으면 SEARCH409_1, 하루 검색 횟수를 넘으면 SEARCH429_1.")
  public ApiResponse<SearchResDTO.Started> start(
      @LoginUserId Long userId, @Valid @RequestBody SearchReqDTO.Start request) {
    return ApiResponse.onSuccess(commandService.start(userId, request));
  }

  @GetMapping(VERSION_PATH + "/progress")
  @Operation(
      summary = "검색 진행 상태",
      description =
          "검색 중 화면이 1.5초마다 읽는다. status 가 IN_PROGRESS 가 아니면 폴링을 멈춘다. COMPLETED 면 결과 화면으로, "
              + "FAILED 면 failureReason 을 보여 준다. 문장 해석(PARSING)이 끝나기 전에는 조건 칸이 null 이다.")
  public ApiResponse<SearchResDTO.Progress> progress(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.progress(userId, searchId, versionNo));
  }

  @PostMapping(VERSION_PATH + "/cancel")
  @Operation(
      summary = "검색 취소",
      description = "진행 중인 검색을 멈춘다. 그 사이 검색이 끝났으면 SEARCH409_2 — FE 는 진행 상태를 다시 읽는다.")
  public ApiResponse<SearchResDTO.Canceled> cancel(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(commandService.cancel(userId, searchId, versionNo));
  }

  @GetMapping(VERSION_PATH)
  @Operation(
      summary = "검색 버전 상세(요청 표)",
      description = "결과 화면의 요청 표. 검색에 쓴 조건과 BE가 채웠거나 넓힌 조건의 안내(note · notices)를 준다.")
  public ApiResponse<SearchResDTO.VersionDetail> version(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.version(userId, searchId, versionNo));
  }

  @GetMapping(VERSION_PATH + "/results")
  @Operation(
      summary = "결과 화면",
      description =
          "결과 화면 한 장. flights 는 항공 1–3순위이고, 항공마다 stays 에 그 일정(체크인 = 가는 편 도착일, 체크아웃 = 오는 편 출발일)에 맞춘 "
              + "숙소 1–3순위가 있다. 기본 선택(selection)은 항공 1순위 + 그 항공의 숙소 1순위다. "
              + "tag 는 RECOMMENDED(추천) · CHEAPEST(최저가) · null. 같은 호텔도 날짜가 다르면 stayOfferId · 금액이 다르니, "
              + "항공을 바꿀 때 같은 호텔을 유지하려면 hotelId 로 찾는다. 고른 조합은 PUT …/combination 으로 바꾼다. "
              + "검색이 끝나기 전에는 flights 가 비어 있고 selection 이 null 이다. 금액은 모두 원 단위 정수다(테스트 데이터라 실제 판매가가 아니다).")
  public ApiResponse<SearchResDTO.Results> results(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.results(userId, searchId, versionNo));
  }

  @GetMapping(VERSION_PATH + "/offers")
  @Operation(
      summary = "추천 조합과 후보 목록",
      description =
          "결과 화면의 추천 조합(options, 1–3개)과 바꿀 수 있는 항공 · 숙소 후보 전체. 후보는 원화 가격이 싼 순서다. "
              + "검색이 끝나기 전에는 목록이 비어 있다. 금액은 모두 원 단위 정수다(테스트 데이터라 실제 판매가가 아니다).")
  public ApiResponse<SearchResDTO.Offers> offers(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.offers(userId, searchId, versionNo));
  }

  @GetMapping(VERSION_PATH + "/combination")
  @Operation(
      summary = "선택한 조합",
      description = "결제 전 화면의 조합. 검색이 끝나면 1순위 추천이 기본으로 선택돼 있다. 아직 없으면 COMBINATION404_1.")
  public ApiResponse<SearchResDTO.Combination> combination(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.combination(userId, searchId, versionNo));
  }

  @PutMapping(VERSION_PATH + "/combination")
  @Operation(
      summary = "조합 변경",
      description =
          "GET …/results 의 flightOfferId · stayOfferId 로 조합을 바꾼다. 금액은 보내지 않는다(서버가 후보 금액으로 다시 계산한다). "
              + "같은 값을 다시 보내도 결과가 같다. 이 검색의 후보가 아니면 COMBINATION400_1(항공) · COMBINATION400_2(숙소), "
              + "숙소 날짜가 그 항공 일정과 다르면 COMBINATION400_4, "
              + "addonIds 를 보내면 COMBINATION400_3, 검색이 끝나지 않았으면 COMBINATION409_1.")
  public ApiResponse<SearchResDTO.Combination> changeCombination(
      @LoginUserId Long userId,
      @PathVariable Long searchId,
      @PathVariable int versionNo,
      @Valid @RequestBody SearchReqDTO.ChangeCombination request) {
    return ApiResponse.onSuccess(combinationService.change(userId, searchId, versionNo, request));
  }
}
