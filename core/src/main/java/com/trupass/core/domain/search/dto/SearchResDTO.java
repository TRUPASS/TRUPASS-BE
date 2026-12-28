package com.trupass.core.domain.search.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.trupass.core.domain.search.entity.enums.AiPickStatus;
import com.trupass.core.domain.search.entity.enums.AlternativeKind;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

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

  /**
   * {@code POST /searches}. 검색은 서버 뒤에서 돈다. 진행 상태를 폴링한다.
   *
   * @param autoPaymentId 자동 결제를 켰으면 그 번호, 아니면 null.
   */
  public record Started(
      Long searchId,
      int versionNo,
      String status,
      String progressStep,
      Instant startedAt,
      @Schema(description = "자동 결제를 켰으면 그 번호, 아니면 null", nullable = true)
          @Nullable Long autoPaymentId) {}

  /**
   * {@code GET …/progress}. 문장 해석(PARSING)이 끝나기 전에는 조건 칸이 모두 null이다.
   *
   * @param providerNames 지금 단계에서 조회 중인 출처 이름. 없으면 빈 배열.
   * @param failureCode FAILED일 때 에러 코드(예: {@code SEARCH422_1}).
   * @param failureReason FAILED일 때 사용자에게 보여 줄 한국어 문장.
   * @param departTimeFrom 출발 시간대 시작, {@code "HH:mm"}(예: {@code "06:00"}). 시간대를 말하지 않으면 null.
   * @param questions NEEDS_INPUT일 때 답해야 할 질문. 다른 상태면 빈 배열.
   * @param activities 지금까지 기록한 일. 오래된 것부터이고 마지막은 마지막으로 기록한 일이라, 이미 끝났을 수 있다. 지금 단계와 상태는 {@code
   *     progressStep}과 {@code status}로 판단한다. 없으면 빈 배열.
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
      @JsonFormat(pattern = "HH:mm") @Schema(type = "string", example = "06:00")
          LocalTime departTimeFrom,
      @JsonFormat(pattern = "HH:mm") @Schema(type = "string", example = "12:00")
          LocalTime departTimeTo,
      Integer adultCount,
      Integer nights,
      Integer flightOfferCount,
      Integer stayOfferCount,
      List<String> providerNames,
      String failureCode,
      String failureReason,
      Instant startedAt,
      Instant completedAt,
      List<Question> questions,
      List<Activity> activities) {}

  /**
   * 검색하는 동안 한 일 하나.
   *
   * @param text 화면에 그대로 보여 줄 문장.
   */
  public record Activity(
      @Schema(example = "하루 일찍 떠나는 일정과 하루 늦게 떠나는 일정을 찾는 중입니다.") String text, Instant at) {}

  /**
   * 검색을 이어 가려고 묻는 질문.
   *
   * @param kind DESTINATION · DATES · TRAVELERS.
   * @param text 화면에 그대로 보여 줄 문장.
   */
  public record Question(String kind, String text, List<QuestionChoice> choices) {}

  /** 질문의 선택지. 질문 종류에 맞는 값만 있고 나머지는 null이다. */
  public record QuestionChoice(
      String label,
      @Schema(description = "DESTINATION일 때 도시 코드", example = "OSA", nullable = true)
          @Nullable String destinationCityCode,
      @Schema(description = "DATES일 때 출발일", nullable = true) @Nullable LocalDate departureDate,
      @Schema(description = "DATES일 때 돌아오는 날", nullable = true) @Nullable LocalDate returnDate,
      @Schema(description = "TRAVELERS일 때 인원", nullable = true) @Nullable Integer travelers) {}

  /** {@code POST …/cancel}. */
  public record Canceled(Long searchId, int versionNo, String status) {}

  /**
   * {@code GET /searches/{searchId}/versions/{versionNo}}. 결과 화면 요청 표.
   *
   * @param latest 이 검색의 최신 버전인지.
   * @param notices BE가 조건을 채웠거나 넓혔을 때 그 안내(조건별 {@code note}와 겹칠 수 있다).
   * @param priceCheckedAt 요금을 조회한 시각. 캐시에서 꺼낸 요금이 섞이면 그중 가장 오래된 조회 시각이다.
   * @param destinationInfo 목적지 여행 정보(외교부 여행경보 · 무비자). 키가 없거나, 국내이거나, 아직 모르면 null이다.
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
      Instant completedAt,
      DestinationInfo destinationInfo) {}

  /** 여행경보 표식의 색조. 경보 단계와 일부 지역 여부로 정한다. */
  public enum AdvisoryTone {
    INFO,
    CAUTION,
    DANGER
  }

  /**
   * 목적지 여행 정보. 외교부 여행경보 요약과 일반여권 무비자 일수다. 둘 다 모르면 만들지 않는다.
   *
   * @param countryCode ISO alpha-2. null이 아니다.
   * @param countryName 한국어 나라 이름. null이 아니다.
   * @param advisoryLevel 가장 높은 경보 단계(1~4). null이면 경보 정보가 없다.
   * @param advisoryLabel 경보 문구. {@code advisoryLevel}이 null이면 null이다.
   * @param advisoryTone 경보 색조. {@code advisoryLevel}이 null이면 null이다.
   * @param visaFreeDays 무비자 체류 일수. null이면 비자가 필요하거나 모른다.
   * @param visaLabel "무비자 90일" · "무비자 3개월" · "비자 필요"에 " · ESTA 필요" · " · 전자여행허가 필요"가 붙을 수 있다.
   *     null이면 모른다.
   * @param checkedAt 사용한 표(경보 · 비자) 중 더 오래된 조회 시각. null이 아니다.
   */
  public record DestinationInfo(
      String countryCode,
      String countryName,
      Integer advisoryLevel,
      String advisoryLabel,
      AdvisoryTone advisoryTone,
      Integer visaFreeDays,
      String visaLabel,
      Instant checkedAt) {}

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
      Instant updatedAt) {

    /** 숙소만 바꾼 사본. */
    public Combination withStay(CombinationStay newStay) {
      return new Combination(
          combinationId,
          searchId,
          versionNo,
          flight,
          newStay,
          addons,
          flightAmount,
          stayAmount,
          addonAmount,
          totalAmount,
          budgetAmount,
          budgetGap,
          currency,
          selectedAt,
          updatedAt);
    }
  }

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

  /**
   * 고른 숙소.
   *
   * @param roomType 객실 이름. 공급사가 주지 않았으면 null.
   * @param latitude 숙소 위도. 공급사가 주지 않았고 이름으로도 찾지 못했으면 null.
   * @param longitude 숙소 경도. {@code latitude}와 함께 null이거나 함께 값이 있다.
   * @param address 공급사가 준 숙소 주소. 모르면 null(이름으로 찾은 위치의 주소는 쓰지 않는다).
   */
  public record CombinationStay(
      Long stayOfferId,
      String hotelName,
      @Schema(nullable = true) String roomType,
      int nights,
      boolean breakfastIncluded,
      @Schema(nullable = true, example = "35.6812") Double latitude,
      @Schema(nullable = true, example = "139.7671") Double longitude,
      @Schema(nullable = true) String address) {

    /** 좌표가 있는지. */
    public boolean located() {
      return latitude != null && longitude != null;
    }

    /** 찾은 좌표를 넣은 사본. 주소는 공급사가 준 값을 그대로 둔다. */
    public CombinationStay withLocation(double lat, double lon) {
      return new CombinationStay(
          stayOfferId, hotelName, roomType, nights, breakfastIncluded, lat, lon, address);
    }
  }

  /**
   * 고른 추가 선택 하나(아직 고를 수 있는 추가 선택이 없어 늘 빈 목록이다). 자리만 잡아 둔다.
   *
   * @param kind {@code BAGGAGE}(위탁 수하물) · {@code BREAKFAST}(조식) · {@code OTHER}.
   */
  public record Addon(Long addonId, String kind, String name, long amount) {}

  /**
   * {@code GET /searches/{searchId}/versions}의 한 줄(결과 화면 오른쪽 검색 기록).
   *
   * @param revisionRequest 이 버전을 만든 수정 요청 문장. 첫 검색(v1)은 null.
   */
  public record VersionSummary(
      int versionNo,
      String status,
      String revisionRequest,
      Instant startedAt,
      Instant completedAt) {}

  /**
   * {@code GET /searches}의 한 줄(새 검색 화면의 최근 검색). 검색마다 다시 열 버전 하나를 준다.
   *
   * @param versionNo 다시 열 버전. 끝났거나 진행 중인 버전 중 가장 최신이다.
   * @param status {@code COMPLETED} 또는 {@code IN_PROGRESS}.
   * @param destinationText 해석한 목적지(예: 도쿄). 문장 해석 전이면 일정 · 인원과 함께 null.
   * @param searchedAt 그 버전을 시작한 시각.
   */
  public record RecentSearch(
      Long searchId,
      int versionNo,
      String status,
      String flightSentence,
      String staySentence,
      String experienceSentence,
      String destinationText,
      LocalDate departureDate,
      LocalDate returnDate,
      Integer nights,
      Integer adultCount,
      Instant searchedAt) {}

  /**
   * {@code GET …/offers}. 결과 화면 한 장. 항공 1–3순위가 있고, 항공마다 그 일정에 맞춘 숙소 1–3순위가 있다. 기본 선택은 항공 1순위 + 그
   * 항공의 숙소 1순위이고 {@code GET …/combination}으로 읽는다. 검색이 끝나기 전에는 {@code flights}가 비어 있다.
   *
   * <p>추천 3건 말고 더 둘러볼 항공은 {@code moreFlights}에 최대 10건 있다. 더보기 항공도 추천 항공과 같은 모양이라 그대로 골라 조합을 바꿀 수
   * 있다.
   *
   * @param adultCount 성인 수. 항공·숙소 금액은 모두 이 인원 기준이다.
   * @param nights 요청한 숙박 수. 항공마다 실제 숙박 수는 {@code stays[].nights}를 본다(날짜를 넓혀 찾으면 다를 수 있다).
   * @param budgetAmount 항공 + 숙소 예산(원). 없으면 null.
   * @param priceCheckedAt 요금을 조회한 시각. 캐시에서 꺼낸 요금이 섞이면 그중 가장 오래된 조회 시각이다.
   * @param dataNotice 요금 안내. 결과에 실제로 들어간 출처만 말한다: Duffel 테스트 모드·LiteAPI 샌드박스 요금은 실제 판매가가 아니라고, 그 밖의
   *     출처(예: Kiwi.com·마이리얼트립) 요금은 조회 시점의 참고 가격이라고 쓴다.
   * @param notices 조건을 채웠거나 넓혔을 때 그 안내(예: 날짜를 앞뒤로 넓혀 찾음).
   * @param flights 추천 항공. 1순위부터 최대 3건.
   * @param moreFlights 더보기 항공. 4순위부터 최대 10건이고 요청 조건에 가까운 순서다. 태그가 없다. 후보가 모자라면 비어 있다.
   * @param aiPicks "취향 반영" 탭의 AI 추천 조합. 검색이 끝나기 전이거나 실패 · 취소했으면 null.
   * @param alternatives 예산 안 조합이 없을 때 날짜를 바꿔 찾은 대안. 싼 순서로 최대 2개. 찾을 필요가 없었거나 못 찾았으면 비어 있다.
   * @param alternativesNotice 요청한 날짜의 조합과 대안 사이에 그대로 보여 줄 안내. 대안이 없으면 null.
   */
  public record Offers(
      Long searchId,
      int versionNo,
      String status,
      Integer adultCount,
      Integer nights,
      Long budgetAmount,
      String currency,
      Instant priceCheckedAt,
      String dataNotice,
      List<String> notices,
      List<OfferFlight> flights,
      List<OfferFlight> moreFlights,
      @Schema(nullable = true) @Nullable AiPicks aiPicks,
      List<Alternative> alternatives,
      @Schema(nullable = true) @Nullable String alternativesNotice) {}

  /**
   * 예산에 맞추려고 날짜를 바꿔 찾은 조합. 항상 예산 안이다. 기본 선택 조합은 바꾸지 않는다. 고르려면 {@code flight.flightOfferId}와 {@code
   * stay.stayOfferId}로 {@code PUT …/combination}을 부른다.
   *
   * @param kind 바꾼 날짜. {@code DEPART_EARLIER}(하루 일찍 출발) · {@code DEPART_LATER}(하루 늦게 출발) · {@code
   *     ONE_NIGHT_LESS}(1박 줄임).
   * @param title 화면에 그대로 보여 줄 문구(예: "하루 늦게 떠나면 예산 안입니다.").
   * @param flight 항공. {@code flights}와 {@code moreFlights}에는 없다.
   * @param stay 숙소. 바꾼 날짜의 요금이다.
   * @param totalAmount 항공 + 숙소 합계(원). 전체 인원 · 전체 숙박 기간 기준이다.
   * @param budgetGap 예산 − 합계. 0 이상이다.
   */
  public record Alternative(
      int rank,
      AlternativeKind kind,
      String title,
      AlternativeFlight flight,
      AiPickStay stay,
      long totalAmount,
      long budgetGap) {}

  /** 대안의 항공. 칸의 뜻은 {@link OfferFlight}와 같고, 순위와 표식, 숙소 목록만 없다. */
  public record AlternativeFlight(
      Long flightOfferId,
      String source,
      String airlineCode,
      String airlineName,
      String cabinClass,
      int passengerCount,
      long priceAmount,
      String baggage,
      FlightLeg outbound,
      FlightLeg inbound) {}

  /**
   * AI가 취향을 반영해 고른 조합. 기본 선택 조합과 자동 결제 대상은 바꾸지 않는다.
   *
   * @param status {@code READY}(조합 있음) · {@code FAILED}(만들지 못함) · {@code NO_TASTE}(숙소 조건 · 여행 목적 ·
   *     관심사가 모두 없어 만들지 않음). 검색할 때 정한 값이라 나중에 관심사를 등록해도 바뀌지 않는다.
   * @param summary AI가 쓴 한 줄 요약. 조합이 없으면 null.
   * @param combinations 1순위부터 최대 3개. {@code READY}가 아니면 비어 있다.
   */
  public record AiPicks(
      AiPickStatus status,
      @Schema(nullable = true) @Nullable String summary,
      List<AiPick> combinations) {}

  /**
   * AI 추천 조합 하나. 금액은 전체 인원 · 전체 숙박 기간(원)이다.
   *
   * @param title AI가 붙인 짧은 제목. 없으면 null.
   * @param reason AI가 쓴 추천 이유. 없으면 null.
   * @param flightOfferId 항공. 자세한 정보는 {@code flights}나 {@code moreFlights}에서 같은 id로 찾는다.
   * @param stay 숙소. 항공의 {@code stays} · {@code moreStays}에 없는 곳일 수 있어 정보를 모두 담는다.
   * @param budgetGap 예산 − 합계. 음수면 예산 초과. 예산이 없으면 null.
   */
  public record AiPick(
      int rank,
      @Schema(nullable = true) @Nullable String title,
      @Schema(nullable = true) @Nullable String reason,
      Long flightOfferId,
      AiPickStay stay,
      long totalAmount,
      @Schema(nullable = true) @Nullable Long budgetGap) {}

  /** AI 추천 조합의 숙소. 칸의 뜻은 {@link OfferStay}와 같고, 항공 안에서의 순위와 표식만 없다. */
  public record AiPickStay(
      Long stayOfferId,
      String source,
      String hotelId,
      String hotelName,
      Integer stars,
      Double reviewScore,
      Integer reviewCount,
      String address,
      @Schema(nullable = true, example = "35.6812") Double latitude,
      @Schema(nullable = true, example = "139.7671") Double longitude,
      String roomType,
      boolean breakfastIncluded,
      Boolean refundable,
      String cancelPolicy,
      LocalDate checkIn,
      LocalDate checkOut,
      int nights,
      long priceAmount,
      String imageUrl) {}

  /**
   * 결과 화면의 항공 한 줄. 금액은 전체 인원 왕복(원).
   *
   * @param rank 1부터. 1이 요청에 가장 가깝다. 추천은 1–3, 더보기는 4부터.
   * @param source 요금 조회처 이름(예: "Duffel").
   * @param airlineCode 화면에 보여 줄 항공사 코드. 판매 항공사가 아니라 실제로 운항하는 항공사다(예: Hahn Air가 판 제주항공 편은 "7C").
   *     공급사가 운항 항공사를 주지 않으면 편명 항공사, 편명 항공사도 모르면 판매 항공사다. 그것도 모르면 null.
   * @param airlineName 화면에 보여 줄 항공사 이름. {@code airlineCode}와 같은 항공사다.
   * @param priceAmount 원화 금액(고정 환율로 바꾼 값).
   * @param baggage 위탁 수하물 한 줄(예: "위탁 수하물 1개 포함"). 모르면 null.
   * @param fit 요청과 얼마나 맞는지 한 줄(예: "요청일보다 하루 이른 12월 17일 오전 7:25 출발").
   * @param tags 항공사 이름 옆 표식. "추천"(1순위) · "최저가"(1순위가 아닌데 셋 중 가장 쌈). 더보기 항공은 빈 목록.
   * @param inbound 오는 편. 편도면 null.
   * @param stayFromAmount {@code stays} 가운데 가장 낮은 숙소 요금. 숙소가 없으면 null.
   * @param stays 이 일정(체크인 = 가는 편 도착일, 체크아웃 = 오는 편 출발일)에 맞춘 숙소 1순위부터. 최대 3곳.
   * @param addons 이 항공에 붙일 수 있는 추가 선택. 아직 없어서 빈 목록이다.
   * @param moreStays 같은 일정의 더보기 숙소. 4순위부터 최대 7곳이고 {@code stays}와 겹치지 않는다. 태그가 없다. 후보가 모자라면 비어 있다.
   */
  public record OfferFlight(
      int rank,
      Long flightOfferId,
      String source,
      String airlineCode,
      String airlineName,
      String cabinClass,
      int passengerCount,
      long priceAmount,
      String baggage,
      String fit,
      List<String> tags,
      FlightLeg outbound,
      FlightLeg inbound,
      Long stayFromAmount,
      List<OfferStay> stays,
      List<OfferAddon> addons,
      List<OfferStay> moreStays) {}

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
   * 항공 하나를 펼쳤을 때 보이는 숙소 한 줄. 금액은 전체 숙박 기간·전체 인원(원).
   *
   * <p>같은 호텔이라도 항공 일정(날짜)이 다르면 {@code stayOfferId}와 금액이 다르다. 항공을 바꿀 때 같은 호텔을 유지하려면 {@code hotelId}로
   * 찾는다.
   *
   * @param rank 이 항공 안에서의 순위. 1부터. 추천은 1–3, 더보기는 4부터.
   * @param source 요금 조회처 이름(예: "LiteAPI").
   * @param hotelId 출처의 호텔 id. 날짜가 달라도 같은 호텔이면 같다.
   * @param reviewScore 10점 만점.
   * @param area 짧은 위치 설명. 아직 없어서 null이다(FE는 address를 쓴다).
   * @param latitude 숙소 위도. 공급사가 주지 않았으면 null(이 목록에는 채우지 않는다. 이름으로 찾은 좌표는 조합 응답에만 채운다).
   * @param longitude 숙소 경도. {@code latitude}와 함께 null이거나 함께 값이 있다.
   * @param refundable 환불 가능 여부. 모르면 null.
   * @param cancelPolicy 무료 취소 기한 한 줄(한국 시간, 예: "12월 18일 15:00까지 무료 취소"). 기한을 모르면 null.
   * @param imageUrl 대표 사진(https). 없으면 null.
   * @param isNew 수정 요청으로 다시 찾은 버전에서 앞 버전 추천(항공 1–3순위의 숙소 1–3순위)에 없던 호텔이면 true. 추천 자리에서만 판단해서 첫
   *     검색이거나 더보기(항공 4순위부터 · 숙소 4순위부터)면 null.
   * @param tags 사진 위 표식. "추천"(1순위) · "최저가". 더보기 숙소는 빈 목록.
   * @param addons 이 숙소에 붙일 수 있는 추가 선택. 아직 없어서 빈 목록이다.
   */
  public record OfferStay(
      int rank,
      Long stayOfferId,
      String source,
      String hotelId,
      String hotelName,
      Integer stars,
      Double reviewScore,
      Integer reviewCount,
      String address,
      @Schema(nullable = true, example = "35.6812") Double latitude,
      @Schema(nullable = true, example = "139.7671") Double longitude,
      String area,
      String roomType,
      boolean breakfastIncluded,
      Boolean refundable,
      String cancelPolicy,
      LocalDate checkIn,
      LocalDate checkOut,
      int nights,
      long priceAmount,
      String imageUrl,
      Boolean isNew,
      List<String> tags,
      List<OfferAddon> addons) {}

  /**
   * 추가 선택 하나(위탁 수하물 · 조식). 금액은 인원 · 기간 전체(원). 아직 만들지 않았다.
   *
   * @param kind {@code BAGGAGE} · {@code BREAKFAST} · {@code OTHER}.
   * @param detail 금액의 기준(예: "성인 2명 왕복").
   */
  public record OfferAddon(Long addonId, String kind, String label, String detail, long amount) {}
}
