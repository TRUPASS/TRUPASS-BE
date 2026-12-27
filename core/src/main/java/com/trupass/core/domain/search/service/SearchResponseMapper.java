package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.ignav.IgnavFlightSearchClient;
import com.trupass.core.domain.search.client.kiwi.KiwiFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.search.client.myrealtrip.MyRealTripFlightSearchClient;
import com.trupass.core.domain.search.client.serpapi.SerpApiStaySearchClient;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchAlternative;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchCondition;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchOption;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 검색 엔티티를 공개 API 응답으로 바꾼다. 상태를 바꾸지 않는다. */
final class SearchResponseMapper {
  /** LiteAPI 식사 코드 중 조식이 들어가는 것(BI 조식 포함, BB 조식, HB 반식, FB 전식, AI 올인클루시브). */
  private static final Set<String> BREAKFAST_BOARDS = Set.of("BI", "BB", "HB", "FB", "AI");

  /** 무료 취소 기한은 사용자가 보는 한국 시간으로 쓴다. */
  private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

  private static final DateTimeFormatter CANCEL_UNTIL =
      DateTimeFormatter.ofPattern("M월 d일 HH:mm", Locale.KOREAN);

  /** 테스트·샌드박스 요금 출처(화면 이름). 결과가 이 출처뿐이면 데이터 안내에 참고 가격 문장을 붙이지 않는다. */
  private static final Set<String> SANDBOX_SOURCE_NAMES =
      Set.of(
          sourceName(DuffelFlightSearchClient.SOURCE), sourceName(LiteApiStaySearchClient.SOURCE));

  /** 테스트 요금이 항공(Duffel)에만 있을 때의 안내. 숙소는 다른 출처 요금이다. */
  private static final String DUFFEL_ONLY_NOTICE = "항공은 Duffel 테스트 모드 데이터라 가격이 실제 판매가가 아닙니다.";

  /** 샌드박스 요금이 숙소(LiteAPI)에만 있을 때의 안내. 항공은 다른 출처 요금이다. */
  private static final String LITEAPI_ONLY_NOTICE = "숙소는 LiteAPI 샌드박스 데이터라 가격이 실제 판매가가 아닙니다.";

  /** 외화 요금을 환율로 원화로 바꾼 값이 결과에 있을 때 데이터 안내 끝에 붙이는 문장. */
  static final String FX_NOTICE = "외화 요금은 환율을 적용해 원화로 바꾼 참고 금액입니다.";

  private SearchResponseMapper() {}

  static SearchResDTO.Question question(SearchQuestion question) {
    return new SearchResDTO.Question(
        question.kind().name(),
        question.text(),
        question.choices().stream()
            .map(c ->
                new SearchResDTO.QuestionChoice(
                    c.label(),
                    c.destinationCityCode(),
                    c.departureDate(),
                    c.returnDate(),
                    c.travelers()))
            .toList());
  }

  static SearchResDTO.Condition condition(SearchCondition condition) {
    return new SearchResDTO.Condition(
        condition.getId(),
        condition.getCategory().name(),
        condition.getLabel(),
        condition.getValue(),
        condition.getNote(),
        condition.isChanged(),
        condition.getSortOrder());
  }

  /**
   * 예산 − 합계(원). 음수면 예산 초과. 예산이 없으면 null.
   *
   * <p>{@link Money}는 음수를 받지 않아서 원 단위 정수로 바로 뺀다. 둘 다 KRW다.
   */
  static Long budgetGap(Long budgetAmount, long totalAmount) {
    if (budgetAmount == null) {
      return null;
    }
    return Math.subtractExact(budgetAmount, totalAmount);
  }

  static SearchResDTO.Combination combination(
      SearchVersion version,
      SearchCombination combination,
      SearchFlightOffer flight,
      SearchStayOffer stay) {
    SearchFlightOffer.Leg inbound = flight.getInbound();
    return new SearchResDTO.Combination(
        combination.getId(),
        version.getSearchId(),
        version.getVersionNo(),
        new SearchResDTO.CombinationFlight(
            flight.getId(),
            flight.getAirlineName(),
            flightNo(flight.getOutbound().flightNumbers()),
            inbound == null ? null : flightNo(inbound.flightNumbers()),
            flight.getCabinClass(),
            flight.getPassengerCount()),
        new SearchResDTO.CombinationStay(
            stay.getId(),
            stay.getHotelName(),
            stay.getRoomType(),
            stay.getNights(),
            breakfastIncluded(stay),
            stay.getLatitude(),
            stay.getLongitude(),
            stay.getAddress()),
        List.of(),
        combination.getFlightAmount(),
        combination.getStayAmount(),
        combination.getAddonAmount(),
        combination.getTotalAmount(),
        version.getBudgetAmount(),
        budgetGap(version.getBudgetAmount(), combination.getTotalAmount()),
        combination.getCurrency(),
        combination.getSelectedAt(),
        combination.getUpdatedAt());
  }

  /**
   * 결과 화면의 항공 한 줄.
   *
   * @param stays 이 항공의 추천 숙소(1–3순위). 순위 순서. 숙소 최저가({@code stayFromAmount})는 이 목록으로만 정한다.
   * @param moreStays 이 항공의 더보기 숙소(4순위부터). 순위 순서.
   */
  static SearchResDTO.OfferFlight offerFlight(
      SearchFlightOffer flight,
      List<SearchResDTO.OfferStay> stays,
      List<SearchResDTO.OfferStay> moreStays) {
    SearchFlightOffer.Leg inbound = flight.getInbound();
    Long stayFromAmount =
        stays.isEmpty()
            ? null
            : stays.stream().mapToLong(SearchResDTO.OfferStay::priceAmount).min().getAsLong();
    return new SearchResDTO.OfferFlight(
        flight.getResultRank(),
        flight.getId(),
        sourceName(flight.getSource()),
        flight.getAirlineCode(),
        flight.getAirlineName(),
        flight.getCabinClass(),
        flight.getPassengerCount(),
        flight.getPriceKrw(),
        baggage(flight.getCheckedBags()),
        flight.getFitText(),
        tags(flight.getTag()),
        leg(flight.getOutbound()),
        inbound == null ? null : leg(inbound),
        stayFromAmount,
        stays,
        List.of(),
        moreStays);
  }

  /**
   * 항공 하나를 펼쳤을 때의 숙소 한 줄.
   *
   * <p>{@code isNew}는 추천 자리(항공 1–3순위의 숙소 1–3순위)에서만 판단한다. 첫 검색이거나 더보기(항공 4순위부터 · 숙소 4순위부터)면 null이다.
   * 앞 버전도 추천 자리의 호텔만 모아 비교해서, 더보기까지 판단하면 앞 버전에서 이미 본 호텔도 거의 다 새 호텔이 된다.
   *
   * @param flightRank 이 숙소를 붙인 항공의 순위.
   * @param previousHotelIds 앞 버전 추천 자리에 있던 호텔 id. 첫 검색이면 null.
   */
  static SearchResDTO.OfferStay offerStay(
      int flightRank, SearchFlightStay link, SearchStayOffer stay, Set<String> previousHotelIds) {
    boolean recommended =
        flightRank <= ResultRanker.FLIGHT_RANKS && link.getStayRank() <= ResultRanker.STAY_RANKS;
    return new SearchResDTO.OfferStay(
        link.getStayRank(),
        stay.getId(),
        sourceName(stay.getSource()),
        stay.getHotelId(),
        stay.getHotelName(),
        stay.getStars(),
        stay.getReviewScore() == null ? null : stay.getReviewScore().doubleValue(),
        stay.getReviewCount(),
        stay.getAddress(),
        stay.getLatitude(),
        stay.getLongitude(),
        null,
        stay.getRoomType(),
        breakfastIncluded(stay),
        stay.getRefundable(),
        cancelPolicy(stay.getRefundable(), stay.getFreeCancelUntil()),
        stay.getCheckinDate(),
        stay.getCheckoutDate(),
        stay.getNights(),
        stay.getPriceKrw(),
        stay.getPhotoUrl(),
        previousHotelIds == null || !recommended
            ? null
            : !previousHotelIds.contains(stay.getHotelId()),
        tags(link.getTag()),
        List.of());
  }

  /** AI 추천 조합 하나. 합계는 저장할 때 core가 계산한 값이다. */
  static SearchResDTO.AiPick aiPick(
      SearchVersion version, SearchOption option, SearchStayOffer stay) {
    return new SearchResDTO.AiPick(
        option.getRank(),
        option.getTitle(),
        option.getReason(),
        option.getFlightOfferId(),
        pickStay(stay),
        option.getTotalKrw(),
        budgetGap(version.getBudgetAmount(), option.getTotalKrw()));
  }

  private static SearchResDTO.AiPickStay pickStay(SearchStayOffer stay) {
    return new SearchResDTO.AiPickStay(
        stay.getId(),
        sourceName(stay.getSource()),
        stay.getHotelId(),
        stay.getHotelName(),
        stay.getStars(),
        stay.getReviewScore() == null ? null : stay.getReviewScore().doubleValue(),
        stay.getReviewCount(),
        stay.getAddress(),
        stay.getLatitude(),
        stay.getLongitude(),
        stay.getRoomType(),
        breakfastIncluded(stay),
        stay.getRefundable(),
        cancelPolicy(stay.getRefundable(), stay.getFreeCancelUntil()),
        stay.getCheckinDate(),
        stay.getCheckoutDate(),
        stay.getNights(),
        stay.getPriceKrw(),
        stay.getPhotoUrl());
  }

  /** 예산에 맞춰 날짜를 바꾼 대안 하나. 합계는 저장할 때 core가 계산한 값이다. */
  static SearchResDTO.Alternative alternative(
      SearchVersion version,
      SearchAlternative alternative,
      SearchFlightOffer flight,
      SearchStayOffer stay) {
    SearchFlightOffer.Leg inbound = flight.getInbound();
    return new SearchResDTO.Alternative(
        alternative.getRank(),
        alternative.getKind(),
        alternative.getKind().getTitle(),
        new SearchResDTO.AlternativeFlight(
            flight.getId(),
            sourceName(flight.getSource()),
            flight.getAirlineCode(),
            flight.getAirlineName(),
            flight.getCabinClass(),
            flight.getPassengerCount(),
            flight.getPriceKrw(),
            baggage(flight.getCheckedBags()),
            leg(flight.getOutbound()),
            inbound == null ? null : leg(inbound)),
        pickStay(stay),
        alternative.getTotalKrw(),
        Math.subtractExact(version.getBudgetAmount(), alternative.getTotalKrw()));
  }

  /**
   * 결과 화면의 데이터 안내. 결과에 실제로 들어간 요금 출처만 말한다.
   *
   * <ul>
   *   <li>Duffel 테스트 모드와 LiteAPI 샌드박스 요금이 둘 다 있거나 결과가 없으면 {@link
   *       TripRecommendationService#DATA_NOTICE} 그대로다.
   *   <li>둘 중 하나만 있으면 그쪽만 테스트 데이터라고 말한다(예: Duffel이 실패해 항공은 모두 Kiwi.com 요금이고 숙소는 LiteAPI 요금).
   *   <li>다른 출처(예: Kiwi.com·마이리얼트립) 요금이 섞이면 그 이름과 함께 조회 시점의 참고 가격이라는 문장을 덧붙인다.
   * </ul>
   *
   * @param flights 화면에 보여 주는 항공 전부(더보기 포함). 항공마다 붙은 숙소의 출처도 본다.
   * @param aiStays AI 추천 조합의 숙소. 순위에 없는 취향 숙소의 출처도 빠지지 않게 본다.
   */
  static String dataNotice(
      List<SearchResDTO.OfferFlight> flights, List<SearchResDTO.AiPickStay> aiStays) {
    return dataNotice(sources(flights, aiStays));
  }

  private static Stream<String> sources(
      List<SearchResDTO.OfferFlight> flights, List<SearchResDTO.AiPickStay> aiStays) {
    return Stream.concat(
        flights.stream()
            .flatMap(flight ->
                Stream.concat(
                    Stream.of(flight.source()),
                    Stream.concat(flight.stays().stream(), flight.moreStays().stream())
                        .map(SearchResDTO.OfferStay::source))),
        aiStays.stream().map(SearchResDTO.AiPickStay::source));
  }

  /**
   * {@link #dataNotice(List, List)}에 더해, 대안에 들어간 출처도 말하고 외화 요금을 원화로 바꾼 값이 있으면 {@link #FX_NOTICE}를
   * 덧붙인다.
   *
   * @param converted 화면에 보여 주는 항공·숙소 중 원화가 아닌 요금이 하나라도 있으면 true.
   */
  static String dataNotice(
      List<SearchResDTO.OfferFlight> flights,
      List<SearchResDTO.AiPickStay> aiStays,
      List<SearchResDTO.Alternative> alternatives,
      boolean converted) {
    String notice =
        dataNotice(
            Stream.concat(
                sources(flights, aiStays),
                alternatives.stream()
                    .flatMap(a -> Stream.of(a.flight().source(), a.stay().source()))));
    return converted ? notice + " " + FX_NOTICE : notice;
  }

  /**
   * @param sourceNames 결과에 들어간 요금 출처의 화면 이름({@link #sourceName}). 겹쳐도 된다.
   */
  static String dataNotice(Stream<String> sourceNames) {
    Set<String> names =
        sourceNames.filter(Objects::nonNull).collect(Collectors.toCollection(TreeSet::new));
    boolean duffel = names.contains(sourceName(DuffelFlightSearchClient.SOURCE));
    boolean liteApi = names.contains(sourceName(LiteApiStaySearchClient.SOURCE));
    String sandbox;
    if (names.isEmpty() || (duffel && liteApi)) {
      sandbox = TripRecommendationService.DATA_NOTICE;
    } else if (duffel) {
      sandbox = DUFFEL_ONLY_NOTICE;
    } else if (liteApi) {
      sandbox = LITEAPI_ONLY_NOTICE;
    } else {
      sandbox = null;
    }
    // 이름순(TreeSet)으로 한 번씩
    List<String> others =
        names.stream().filter(name -> !SANDBOX_SOURCE_NAMES.contains(name)).toList();
    if (others.isEmpty()) {
      // 결과가 없거나 테스트·샌드박스 출처뿐이라 sandbox 가 비지 않는다
      return sandbox;
    }
    String reference = String.join("·", others) + " 요금은 조회 시점의 참고 가격입니다.";
    return sandbox == null ? reference : sandbox + " " + reference;
  }

  /** 저장한 표식 코드를 화면 문구로 바꾼다. FE는 받은 문구를 그대로 보여 준다. 표식이 없으면 빈 목록. */
  static List<String> tags(String tag) {
    if (tag == null) {
      return List.of();
    }
    return switch (tag) {
      case ResultRanker.TAG_RECOMMENDED -> List.of("추천");
      case ResultRanker.TAG_CHEAPEST -> List.of("최저가");
      default -> List.of(tag);
    };
  }

  /** 저장한 출처 코드를 화면에 쓰는 이름으로(예: {@code DUFFEL_TEST} → "Duffel"). 모르는 코드는 그대로 둔다. */
  static String sourceName(String source) {
    if (source == null) {
      return null;
    }
    return switch (source) {
      case DuffelFlightSearchClient.SOURCE -> "Duffel";
      case LiteApiStaySearchClient.SOURCE -> "LiteAPI";
      case KiwiFlightSearchClient.SOURCE -> "Kiwi.com";
      case IgnavFlightSearchClient.SOURCE -> "Ignav";
      case SerpApiStaySearchClient.SOURCE -> "Google Hotels(SerpApi)";
      // 항공과 숙소가 같은 코드를 쓴다(MyRealTripStaySearchClient.SOURCE).
      case MyRealTripFlightSearchClient.SOURCE -> "마이리얼트립";
      default -> source;
    };
  }

  /** 1인 기준 위탁 수하물 개수를 한 줄로. 모르면 null. */
  static String baggage(Integer checkedBags) {
    if (checkedBags == null) {
      return null;
    }
    return checkedBags > 0 ? "위탁 수하물 " + checkedBags + "개 포함" : "위탁 수하물 별도";
  }

  /**
   * 무료 취소 기한을 한국 시간 한 줄로(예: "12월 18일 15:00까지 무료 취소"). 환불이 안 되거나 기한을 모르면 null이고, 그때 FE는 {@code
   * refundable}로 "무료 취소 가능" · "환불 불가"를 보여 준다.
   */
  static String cancelPolicy(Boolean refundable, Instant freeCancelUntil) {
    if (!Boolean.TRUE.equals(refundable) || freeCancelUntil == null) {
      return null;
    }
    return CANCEL_UNTIL.format(freeCancelUntil.atZone(KOREA)) + "까지 무료 취소";
  }

  /**
   * 이 항공 일정에 맞는 숙소 날짜. 가는 편이 도착한 날 체크인, 오는 편이 출발하는 날 체크아웃({@link ResultRanker}와 같은 규칙). 편도이거나 시각이
   * 없으면 null.
   */
  static ResultRanker.StayDates stayDates(SearchFlightOffer flight) {
    SearchFlightOffer.Leg outbound = flight.getOutbound();
    SearchFlightOffer.Leg inbound = flight.getInbound();
    if (outbound.arrivingAt() == null || inbound == null || inbound.departingAt() == null) {
      return null;
    }
    return new ResultRanker.StayDates(
        outbound.arrivingAt().toLocalDate(), inbound.departingAt().toLocalDate());
  }

  static SearchResDTO.FlightLeg leg(SearchFlightOffer.Leg leg) {
    return new SearchResDTO.FlightLeg(
        leg.origin(),
        leg.destination(),
        leg.departingAt(),
        leg.arrivingAt(),
        leg.durationMinutes(),
        leg.stops(),
        flightNo(leg.flightNumbers()));
  }

  /**
   * {@code "KE703,KE5703"} → {@code "KE 703, KE 5703"}. 항공사 코드(2자리)와 숫자 사이를 띄운다. 형식이 다르면 그대로 둔다.
   */
  static String flightNo(String flightNumbers) {
    if (flightNumbers == null || flightNumbers.isBlank()) {
      return null;
    }
    return Arrays.stream(flightNumbers.split(","))
        .map(String::trim)
        .filter(n -> !n.isEmpty())
        .map(n -> n.replaceFirst("^([A-Z0-9]{2})(\\d{1,4}[A-Z]?)$", "$1 $2"))
        .collect(Collectors.joining(", "));
  }

  static boolean breakfastIncluded(SearchStayOffer stay) {
    return breakfastIncluded(stay.getBoardType(), stay.getBoardName());
  }

  /** 식사 코드로 먼저 보고, 모르는 코드면 식사 이름으로 본다. */
  static boolean breakfastIncluded(String boardType, String boardName) {
    if (boardType != null && BREAKFAST_BOARDS.contains(boardType.toUpperCase(Locale.ROOT))) {
      return true;
    }
    if (boardName == null) {
      return false;
    }
    String lower = boardName.toLowerCase(Locale.ROOT);
    return lower.contains("breakfast") || boardName.contains("조식");
  }
}
