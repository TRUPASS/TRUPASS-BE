package com.trupass.core.domain.search.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

public final class SearchResDTO {
  private SearchResDTO() {}

  /**
   * 추천 조합 결과.
   *
   * @param assumptions 빠진 조건을 채웠거나 조건을 풀었을 때 그 내용.
   * @param options AI가 고른 조합, 1–3개. 합계는 core가 계산했다.
   * @param flightCandidates AI에게 보여 준 항공 후보 전체.
   * @param timingsMs 단계별 걸린 시간(ms). plan, flightSearch, staySearch, recommend, total.
   */
  public record Recommendation(
      Criteria criteria,
      List<String> assumptions,
      String summary,
      List<Option> options,
      List<Flight> flightCandidates,
      List<Stay> stayCandidates,
      Ai ai,
      Map<String, Long> timingsMs,
      String dataNotice) {}

  /** 검색에 실제로 쓴 조건. */
  public record Criteria(
      City origin,
      City destination,
      LocalDate departureDate,
      LocalDate returnDate,
      int nights,
      int adults,
      Long budgetKrw,
      Double minReviewScore,
      String departurePeriod) {}

  public record City(String code, String name) {}

  /**
   * @param totalKrw 항공(전체 인원 왕복) + 숙소(전체 기간) 원화 합계.
   * @param withinBudget 예산 안인지. 예산을 말하지 않았으면 {@code null}.
   */
  public record Option(
      int rank,
      String title,
      String reason,
      Flight flight,
      Stay stay,
      long totalKrw,
      Boolean withinBudget) {}

  /**
   * @param price 소스가 준 원래 금액(예: {@code "401.40"}).
   * @param priceKrw 고정 환율로 바꾼 원화. 예산 비교·정렬에 쓴다.
   */
  public record Flight(
      String key,
      String source,
      String carrier,
      String price,
      String currency,
      long priceKrw,
      Instant expiresAt,
      List<Slice> slices) {}

  /** 편도 하나. 시각은 공항 현지 시각. */
  public record Slice(
      String from,
      String to,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt,
      Long durationMinutes,
      int stops,
      List<String> flightNumbers) {}

  /** 숙소 하나. 예약에 쓰는 offer id는 1,000자가 넘어 응답에 넣지 않는다. */
  public record Stay(
      String key,
      String source,
      String hotelId,
      String name,
      Integer stars,
      Double reviewScore,
      Integer reviewCount,
      String address,
      Double latitude,
      Double longitude,
      String room,
      String boardType,
      String boardName,
      boolean refundable,
      String price,
      String currency,
      long priceKrw) {}

  /** AI 호출 정보. 토큰은 두 호출의 합. */
  public record Ai(
      Boolean planGeminiCalled,
      Boolean recommendGeminiCalled,
      Integer promptTokens,
      Integer outputTokens) {}

  // ---- 공개 검색 API (/searches) ----

  /** {@code POST /searches}. 검색은 서버 뒤에서 돈다. 진행 상태를 폴링한다. */
  public record Started(
      Long searchId, int versionNo, String status, String progressStep, Instant startedAt) {}

  /**
   * {@code GET …/progress}. 문장 해석(PARSING)이 끝나기 전에는 조건 칸이 모두 null이다.
   *
   * @param providerNames 지금 단계에서 조회 중인 출처 이름. 없으면 빈 배열.
   * @param failureCode FAILED일 때 에러 코드(예: {@code SEARCH422_1}).
   * @param failureReason FAILED일 때 사용자에게 보여 줄 한국어 문장.
   */
  public record Progress(
      Long searchId,
      int versionNo,
      String status,
      String progressStep,
      String flightSentence,
      String staySentence,
      String experienceSentence,
      String revisionRequest,
      String originCountry,
      String originCountryCode,
      String originCity,
      String destinationCountry,
      String destinationCountryCode,
      String destinationCity,
      LocalDate departDateFrom,
      LocalDate departDateTo,
      LocalDate returnDate,
      LocalTime departTimeFrom,
      LocalTime departTimeTo,
      Integer adultCount,
      Integer nights,
      Integer flightOfferCount,
      Integer stayOfferCount,
      List<String> providerNames,
      String failureCode,
      String failureReason,
      Instant startedAt,
      Instant completedAt) {}

  /** {@code POST …/cancel}. */
  public record Canceled(Long searchId, int versionNo, String status) {}

  /**
   * {@code GET /searches/{searchId}/versions/{versionNo}}. 결과 화면 요청 표.
   *
   * @param latest 이 검색의 최신 버전인지.
   * @param notices BE가 조건을 채웠거나 넓혔을 때 그 안내(조건별 {@code note}와 겹칠 수 있다).
   */
  public record VersionDetail(
      Long searchId,
      int versionNo,
      boolean latest,
      String status,
      String flightSentence,
      String staySentence,
      String experienceSentence,
      String revisionRequest,
      String changeSummary,
      List<Condition> conditions,
      List<String> notices,
      Integer adultCount,
      Integer nights,
      Long budgetAmount,
      Instant priceCheckedAt,
      Instant startedAt,
      Instant completedAt) {}

  /**
   * 요청 표 한 줄.
   *
   * @param category {@code FLIGHT}·{@code STAY}·{@code EXPERIENCE}.
   * @param note BE가 채워 넣었거나 넓혀 잡은 조건의 설명. 없으면 null.
   */
  public record Condition(
      Long conditionId,
      String category,
      String label,
      String value,
      String note,
      boolean changed,
      int sortOrder) {}

  /**
   * {@code GET·PUT …/combination}. 선택한 조합. 금액은 모두 원 단위 정수다.
   *
   * @param addons 추가 선택. 아직 없어서 항상 빈 배열.
   * @param budgetGap 예산 − 합계. 음수면 예산 초과. 예산이 없으면 null.
   */
  public record Combination(
      Long combinationId,
      Long searchId,
      int versionNo,
      CombinationFlight flight,
      CombinationStay stay,
      List<Addon> addons,
      long flightAmount,
      long stayAmount,
      long addonAmount,
      long totalAmount,
      Long budgetAmount,
      Long budgetGap,
      String currency,
      Instant selectedAt,
      Instant updatedAt) {}

  /**
   * @param outboundFlightNo 가는 편 편명(예: {@code "KE 703"}). 경유면 쉼표로 잇는다.
   * @param inboundFlightNo 오는 편 편명. 편도면 null.
   */
  public record CombinationFlight(
      Long flightOfferId,
      String airlineName,
      String outboundFlightNo,
      String inboundFlightNo,
      String cabinClass,
      int passengerCount) {}

  public record CombinationStay(
      Long stayOfferId, String hotelName, String roomType, int nights, boolean breakfastIncluded) {}

  /** 추가 선택(아직 없다). 자리만 잡아 둔다. */
  public record Addon(Long addonId, String name, long amount) {}

  /**
   * {@code GET …/offers}. 결과 화면의 추천 조합과 바꿀 수 있는 항공·숙소 후보 전체. 검색이 끝나기 전에는 목록이 비어 있다.
   *
   * @param dataNotice 테스트 데이터라 실제 판매가가 아니라는 안내.
   * @param notices BE가 조건을 채웠거나 넓혔을 때 그 안내.
   */
  public record Offers(
      Long searchId,
      int versionNo,
      String status,
      String summary,
      Long budgetAmount,
      String currency,
      Instant priceCheckedAt,
      String dataNotice,
      List<String> notices,
      List<OfferOption> options,
      List<FlightOffer> flights,
      List<StayOffer> stays) {}

  /**
   * AI가 고른 추천 조합. {@code flightOfferId}·{@code stayOfferId}를 {@code PUT …/combination}에 그대로 보내면 이
   * 조합이 선택된다.
   *
   * @param totalAmount 항공 + 숙소 원화 합계.
   * @param withinBudget 예산 안인지. 예산이 없으면 null.
   */
  public record OfferOption(
      Long optionId,
      int rank,
      String title,
      String reason,
      Long flightOfferId,
      Long stayOfferId,
      long totalAmount,
      Boolean withinBudget) {}

  /**
   * 항공 후보 하나. 금액은 전체 인원 왕복.
   *
   * @param priceAmount 원화 금액(고정 환율로 바꾼 값). 합계·정렬에 쓴다.
   * @param originalPrice 출처가 준 원래 금액(예: {@code "401.40"}).
   */
  public record FlightOffer(
      Long flightOfferId,
      String source,
      String airlineCode,
      String airlineName,
      String cabinClass,
      int passengerCount,
      long priceAmount,
      String originalPrice,
      String originalCurrency,
      FlightLeg outbound,
      FlightLeg inbound,
      Instant expiresAt) {}

  /** 편도 하나. 시각은 공항 현지 시각. */
  public record FlightLeg(
      String origin,
      String destination,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt,
      Integer durationMinutes,
      int stops,
      String flightNo) {}

  /**
   * 숙소 후보 하나. 금액은 전체 숙박 기간.
   *
   * @param reviewScore 10점 만점.
   * @param priceAmount 원화 금액(고정 환율로 바꾼 값).
   */
  public record StayOffer(
      Long stayOfferId,
      String source,
      String hotelName,
      Integer stars,
      Double reviewScore,
      Integer reviewCount,
      String address,
      Double latitude,
      Double longitude,
      String roomType,
      String boardType,
      String boardName,
      boolean breakfastIncluded,
      Boolean refundable,
      int nights,
      long priceAmount,
      String originalPrice,
      String originalCurrency) {}

  /**
   * {@code GET …/results}. 결과 화면 한 장. 항공 1–3순위가 있고, 항공마다 펼치면 그 일정에 맞춘 숙소 1–3순위가 있다. 기본 선택은 항공 1순위 +
   * 그 항공의 숙소 1순위다. 검색이 끝나기 전에는 {@code flights}가 비어 있고 {@code selection}이 null이다.
   *
   * @param adultCount 성인 수. 항공·숙소 금액은 모두 이 인원 기준이다.
   * @param budgetAmount 항공 + 숙소 예산(원). 없으면 null.
   * @param priceCheckedAt 요금을 조회한 시각.
   * @param dataNotice 테스트 데이터라 실제 판매가가 아니라는 안내.
   * @param notices 조건을 채웠거나 넓혔을 때 그 안내(예: 날짜를 앞뒤로 넓혀 찾음).
   * @param flights 항공 1순위부터.
   * @param selection 지금 고른 조합. 없으면 null.
   */
  public record Results(
      Long searchId,
      int versionNo,
      String status,
      String summary,
      Integer adultCount,
      Long budgetAmount,
      String currency,
      Instant priceCheckedAt,
      String dataNotice,
      List<String> notices,
      List<ResultFlight> flights,
      Selection selection) {}

  /**
   * 결과 화면의 항공 한 줄. 금액은 전체 인원 왕복.
   *
   * @param rank 1부터.
   * @param tag {@code RECOMMENDED}(추천, 1순위) · {@code CHEAPEST}(최저가, 1순위가 아닌데 셋 중 가장 쌈). 없으면 null.
   * @param fitText 요청과 얼마나 맞는지 한 줄(예: "요청일보다 하루 이른 12월 17일 오전 7:25 출발").
   * @param checkedBags 1인당 위탁 수하물 개수. 0이면 별도, 모르면 null.
   * @param priceAmount 원화 금액(고정 환율로 바꾼 값).
   * @param originalPrice 출처가 준 원래 금액(예: {@code "401.40"}).
   * @param checkinDate 이 항공 일정의 숙소 체크인 날짜(가는 편 도착일).
   * @param checkoutDate 숙소 체크아웃 날짜(오는 편 출발일).
   * @param stays 이 일정에 맞춘 숙소 1순위부터.
   */
  public record ResultFlight(
      Long flightOfferId,
      int rank,
      String tag,
      String fitText,
      String source,
      String airlineCode,
      String airlineName,
      String cabinClass,
      Integer checkedBags,
      int passengerCount,
      long priceAmount,
      String originalPrice,
      String originalCurrency,
      ResultLeg outbound,
      ResultLeg inbound,
      LocalDate checkinDate,
      LocalDate checkoutDate,
      Integer nights,
      List<ResultStay> stays) {}

  /**
   * 편도 하나. 시각은 공항 현지 시각.
   *
   * @param flightNo 예: {@code "KE 703"}. 경유면 쉼표로 이어 붙인다.
   * @param originAirportName 한국어 공항 이름(예: "인천"). 모르는 공항이면 null.
   */
  public record ResultLeg(
      String flightNo,
      String originAirport,
      String originAirportName,
      String destinationAirport,
      String destinationAirportName,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt,
      Integer durationMinutes,
      int stops) {}

  /**
   * 항공 하나를 펼쳤을 때 보이는 숙소 한 줄. 금액은 전체 숙박 기간·전체 인원.
   *
   * <p>같은 호텔이라도 항공 일정(날짜)이 다르면 {@code stayOfferId}와 금액이 다르다. 항공을 바꿀 때 같은 호텔을 유지하려면 {@code hotelId}로
   * 찾는다.
   *
   * @param rank 1부터.
   * @param tag {@code RECOMMENDED}(추천, 1순위) · {@code CHEAPEST}(최저가). 없으면 null.
   * @param reviewScore 10점 만점.
   * @param refundable 환불 가능 여부. 모르면 null.
   * @param freeCancelUntil 이 시각까지 무료 취소. 없거나 모르면 null.
   * @param priceAmount 원화 금액(고정 환율로 바꾼 값).
   */
  public record ResultStay(
      Long stayOfferId,
      int rank,
      String tag,
      String source,
      String hotelId,
      String hotelName,
      Integer stars,
      Double reviewScore,
      Integer reviewCount,
      String address,
      Double latitude,
      Double longitude,
      String photoUrl,
      String roomType,
      String boardType,
      String boardName,
      boolean breakfastIncluded,
      Boolean refundable,
      Instant freeCancelUntil,
      LocalDate checkinDate,
      LocalDate checkoutDate,
      int nights,
      long priceAmount,
      String originalPrice,
      String originalCurrency) {}

  /**
   * 지금 고른 조합. 바꾸려면 {@code PUT …/combination}.
   *
   * @param budgetGap 예산 − 합계(원). 음수면 예산 초과. 예산이 없으면 null.
   */
  public record Selection(
      Long flightOfferId,
      Long stayOfferId,
      long flightAmount,
      long stayAmount,
      long totalAmount,
      Long budgetGap) {}
}
