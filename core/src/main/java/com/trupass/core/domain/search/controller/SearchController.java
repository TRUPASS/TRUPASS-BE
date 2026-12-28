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
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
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
              + "이미 진행 중인 검색이 있으면 SEARCH409_1, 하루 검색 횟수를 넘으면 SEARCH429_1. "
              + "askBack 을 true 로 보내면 목적지나 여행 날짜를 알 수 없을 때 실패로 끝내지 않고 NEEDS_INPUT 으로 멈춰 질문을 준다"
              + "(GET …/progress 의 questions). 보내지 않거나 autoPayment 를 함께 보내면 되묻지 않는다. "
              + "autoPayment 를 보내면 검색이 끝난 뒤 1순위 조합을 메일로 알리고 3분 뒤 등록된 카드로 결제한다. 켤 수 없으면 검색도 "
              + "시작하지 않는다: 여행자 칸이 틀리거나 동의하지 않았으면 COMMON400_1, 자동 결제를 열지 않았으면 AUTOPAY503_1, 이미 기다리는 "
              + "자동 결제가 있으면 AUTOPAY409_1, 유효한 결제 권한이 없으면 MANDATE404_2, 권한의 승인 방식이 AUTO_AFTER_NOTICE 가 "
              + "아니면 MANDATE409_2, 항공 · 숙소를 허용하지 않은 권한이면 MANDATE422_1, 카드를 쓸 수 없으면 PAYMENT404_2, 내 여행자가 "
              + "아니면 TRAVELER404_1, 여권 정보가 없는 여행자가 있으면 CHECKOUT400_3, 결제사가 결제 취소를 못 하는 설정이면 CHECKOUT503_1.")
  public ApiResponse<SearchResDTO.Started> start(
      @LoginUserId Long userId, @Valid @RequestBody SearchReqDTO.Start request) {
    return ApiResponse.onSuccess(commandService.start(userId, request));
  }

  @GetMapping
  @Operation(
      summary = "최근 검색",
      description =
          "새 검색 화면의 최근 검색. 내 검색을 최근에 한 것부터 limit 건(기본 5, 1–20) 준다. 검색마다 한 줄이고, 줄의 versionNo 는 "
              + "다시 열 버전(COMPLETED · IN_PROGRESS · NEEDS_INPUT 인 버전 중 가장 최신)이다. COMPLETED 면 결과 화면으로, 나머지는 "
              + "검색 중 화면으로 연다. 실패 · 취소한 버전만 있는 검색은 나오지 않는다. 문장 해석이 끝나기 전에는 "
              + "destinationText · 일정 · 인원이 null 이다. limit 이 범위를 벗어나면 COMMON400_1.")
  public ApiResponse<List<SearchResDTO.RecentSearch>> recent(
      @LoginUserId Long userId, @RequestParam(defaultValue = "5") @Min(1) @Max(20) int limit) {
    return ApiResponse.onSuccess(queryService.recent(userId, limit));
  }

  @GetMapping(VERSION_PATH + "/progress")
  @Operation(
      summary = "검색 진행 상태",
      description =
          "검색 중 화면이 1.5초마다 읽는다. status 가 IN_PROGRESS 가 아니면 폴링을 멈춘다. COMPLETED 면 결과 화면으로, "
              + "FAILED 면 failureReason 을, NEEDS_INPUT 이면 questions 를 보여 준다. 문장 해석(PARSING)이 끝나기 전에는 조건 칸이 null 이다. "
              + "activities 는 지금까지 한 일을 오래된 것부터 준다. text 를 그대로 보여 준다.")
  public ApiResponse<SearchResDTO.Progress> progress(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.progress(userId, searchId, versionNo));
  }

  @PostMapping(VERSION_PATH + "/answers")
  @Operation(
      summary = "되묻기 답변",
      description =
          "NEEDS_INPUT 으로 멈춘 검색의 질문에 답한다. 같은 버전이 IN_PROGRESS 로 돌아가므로 GET …/progress 를 다시 폴링한다. "
              + "하루 검색 횟수에는 세지 않는다. 질문의 선택지 값을 그대로 보내거나 직접 고른 값을 보낸다. 돌아오는 날을 비우면 2박 3일, "
              + "인원을 모르면 1명으로 검색한다. 답이 모자라거나 틀리면 SEARCH422_1 – 6 이고 검색은 계속 답을 기다린다. "
              + "답을 기다리는 검색이 아니면 SEARCH409_3, 다른 검색이 진행 중이면 SEARCH409_1, 질문한 지 30분이 지났으면 SEARCH410_1.")
  public ApiResponse<SearchResDTO.Started> answer(
      @LoginUserId Long userId,
      @PathVariable Long searchId,
      @PathVariable int versionNo,
      @Valid @RequestBody SearchReqDTO.Answer request) {
    return ApiResponse.onSuccess(commandService.answer(userId, searchId, versionNo, request));
  }

  @PostMapping(VERSION_PATH + "/cancel")
  @Operation(
      summary = "검색 취소",
      description =
          "진행 중이거나 답을 기다리는(NEEDS_INPUT) 검색을 멈춘다. 그 사이 검색이 끝났으면 SEARCH409_2 — FE 는 진행 상태를 다시 읽는다.")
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

  @GetMapping("/{searchId}/versions")
  @Operation(
      summary = "검색 기록",
      description =
          "결과 화면 오른쪽 검색 기록. 이 검색의 버전 전체를 최신부터 준다. revisionRequest 는 그 버전을 만든 수정 요청이고, 첫 검색(v1)은 null 이다.")
  public ApiResponse<List<SearchResDTO.VersionSummary>> versions(
      @LoginUserId Long userId, @PathVariable Long searchId) {
    return ApiResponse.onSuccess(queryService.versions(userId, searchId));
  }

  @PostMapping("/{searchId}/versions")
  @Operation(
      summary = "수정 요청으로 다시 검색",
      description =
          "결과 화면 아래 입력창의 수정 요청으로 새 버전을 만들어 다시 찾는다. 처음 문장 3개는 그대로 두고 수정 요청을 덧붙인다. "
              + "새 versionNo 로 GET …/progress 를 폴링한다. 끝나면 요청 표에서 바뀐 줄은 changed = true 이고, changeSummary 에 "
              + "바뀐 내용이 한 줄로 들어간다. 비교 대상은 앞의 가장 가까운 끝난 버전이다(앞 버전이 실패했으면 그 앞). "
              + "이 검색의 자동 결제가 기다리고 있었으면 멈춘다. "
              + "진행 중인 검색이 있으면 SEARCH409_1, 하루 검색 횟수를 넘으면 SEARCH429_1, 없는 검색이면 SEARCH404_1.")
  public ApiResponse<SearchResDTO.Started> revise(
      @LoginUserId Long userId,
      @PathVariable Long searchId,
      @Valid @RequestBody SearchReqDTO.Revise request) {
    return ApiResponse.onSuccess(commandService.revise(userId, searchId, request));
  }

  @GetMapping(VERSION_PATH + "/offers")
  @Operation(
      summary = "결과 화면",
      description =
          "결과 화면 한 장. flights 는 항공 1–3순위이고, 항공마다 stays 에 그 일정(체크인 = 가는 편 도착일, 체크아웃 = 오는 편 출발일)에 맞춘 "
              + "숙소 1–3순위가 있다. 기본 선택은 항공 1순위 + 그 항공의 숙소 1순위이고 GET …/combination 으로 읽는다. "
              + "더 둘러볼 후보는 moreFlights(항공 4순위부터 최대 10건)와 항공마다 moreStays(숙소 4순위부터 최대 7곳)에 있다. "
              + "더보기는 태그가 없고 요청 조건에 가까운 순서이며, 후보가 모자라면 빈 배열이다. 더보기 항공·숙소도 PUT …/combination 으로 고를 수 있다. "
              + "airlineCode · airlineName 은 판매 항공사가 아니라 실제로 운항하는 항공사다. "
              + "공급사가 운항 항공사를 주지 않으면 편명 항공사, 편명 항공사도 모르면 판매 항공사다. "
              + "tags 는 화면에 그대로 쓰는 문구(\"추천\" · \"최저가\")다. 같은 호텔도 날짜가 다르면 stayOfferId · 금액이 다르니, "
              + "항공을 바꿀 때 같은 호텔을 유지하려면 hotelId 로 찾는다. 수정 요청으로 만든 버전에서는 앞 버전 추천(항공 1–3순위의 숙소 1–3순위)에 없던 호텔의 isNew 가 true 다. "
              + "isNew 는 추천 자리에서만 판단해서 더보기(moreFlights 의 숙소 · moreStays)는 null 이다. "
              + "aiPicks 는 \"취향 반영\" 탭에 쓰는 AI 추천 조합(최대 3개)이다. status 가 READY 면 combinations 에 조합과 이유가 있고, "
              + "FAILED 면 만들지 못한 것, NO_TASTE 면 숙소 조건 · 여행 목적 · 관심사가 모두 없어 만들지 않은 것이다. "
              + "항공은 flightOfferId 로 flights · moreFlights 에서 찾고, 숙소는 목록에 없는 곳일 수 있어 stay 에 정보를 모두 준다. "
              + "탭만 바꾸면 선택한 조합은 그대로이고, 조합을 고르면 PUT …/combination 으로 바꾼다. budgetGap 이 음수면 예산 초과다. "
              + "alternatives 는 예산 안 조합이 하나도 없을 때 날짜를 바꿔 찾은 대안(최대 2개)이다. 하루 일찍 · 늦게 떠나기를 먼저 찾고, 없으면 1박을 줄여 찾는다. "
              + "요청한 날짜의 조합(flights)을 위에 두고, alternativesNotice 를 보여 준 뒤 그 아래에 놓는다. 모두 예산 안이고 title 은 화면에 그대로 쓰는 문구다. 기본 선택은 바뀌지 않으며, 고르면 flight.flightOfferId 와 stay.stayOfferId 로 PUT …/combination 을 부른다. "
              + "예산을 말하지 않았거나 예산 안 조합이 있거나 자동 결제를 켠 검색이면 비어 있다. "
              + "검색이 끝나기 전에는 flights 가 비어 있고 aiPicks 가 null 이다. 금액은 모두 원 단위 정수다. "
              + "출처마다 요금 성격이 달라서(Duffel · LiteAPI 는 테스트 요금이라 실제 판매가가 아니고, "
              + "Kiwi.com · 마이리얼트립은 조회 시점의 참고 가격) 결과에 들어간 출처의 안내를 dataNotice 에 준다.")
  public ApiResponse<SearchResDTO.Offers> offers(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.offers(userId, searchId, versionNo));
  }

  @GetMapping(VERSION_PATH + "/combination")
  @Operation(
      summary = "선택한 조합",
      description =
          "지금 고른 조합. 검색이 끝나면 항공 1순위 + 그 항공의 숙소 1순위가 기본으로 선택돼 있다. 아직 없으면 COMBINATION404_1.")
  public ApiResponse<SearchResDTO.Combination> combination(
      @LoginUserId Long userId, @PathVariable Long searchId, @PathVariable int versionNo) {
    return ApiResponse.onSuccess(queryService.combination(userId, searchId, versionNo));
  }

  @PutMapping(VERSION_PATH + "/combination")
  @Operation(
      summary = "조합 변경",
      description =
          "GET …/offers 의 flights[].flightOfferId · flights[].stays[].stayOfferId 로 조합을 바꾼다. 더보기(moreFlights · moreStays)와 AI 추천 조합(aiPicks) · 대안(alternatives)의 id 도 된다. "
              + "금액은 보내지 않는다(서버가 후보 금액으로 다시 계산한다). "
              + "다른 조합으로 바꾸면 이 검색의 자동 결제가 기다리고 있었을 때 멈춘다. "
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
