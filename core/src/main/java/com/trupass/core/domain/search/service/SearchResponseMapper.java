package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchCondition;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchOption;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.global.common.Money;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** 검색 엔티티를 공개 API 응답으로 바꾼다. 상태를 바꾸지 않는다. */
final class SearchResponseMapper {
  /** LiteAPI 식사 코드 중 조식이 들어가는 것(BI 조식 포함, BB 조식, HB 반식, FB 전식, AI 올인클루시브). */
  private static final Set<String> BREAKFAST_BOARDS = Set.of("BI", "BB", "HB", "FB", "AI");

  private SearchResponseMapper() {}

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
            breakfastIncluded(stay)),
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

  static SearchResDTO.OfferOption option(SearchOption option) {
    return new SearchResDTO.OfferOption(
        option.getId(),
        option.getRank(),
        option.getTitle(),
        option.getReason(),
        option.getFlightOfferId(),
        option.getStayOfferId(),
        option.getTotalKrw(),
        option.getWithinBudget());
  }

  static SearchResDTO.FlightOffer flight(SearchFlightOffer offer) {
    return new SearchResDTO.FlightOffer(
        offer.getId(),
        offer.getSource(),
        offer.getAirlineCode(),
        offer.getAirlineName(),
        offer.getCabinClass(),
        offer.getPassengerCount(),
        offer.getPriceKrw(),
        originalPrice(offer.getPriceAmount(), offer.getPriceCurrency()),
        offer.getPriceCurrency(),
        leg(offer.getOutbound()),
        offer.getInbound() == null ? null : leg(offer.getInbound()),
        offer.getExpiresAt());
  }

  static SearchResDTO.StayOffer stay(SearchStayOffer offer) {
    return new SearchResDTO.StayOffer(
        offer.getId(),
        offer.getSource(),
        offer.getHotelName(),
        offer.getStars(),
        offer.getReviewScore() == null ? null : offer.getReviewScore().doubleValue(),
        offer.getReviewCount(),
        offer.getAddress(),
        offer.getLatitude(),
        offer.getLongitude(),
        offer.getRoomType(),
        offer.getBoardType(),
        offer.getBoardName(),
        breakfastIncluded(offer),
        offer.getRefundable(),
        offer.getNights(),
        offer.getPriceKrw(),
        originalPrice(offer.getPriceAmount(), offer.getPriceCurrency()),
        offer.getPriceCurrency());
  }

  /**
   * 결과 화면의 항공 한 줄.
   *
   * @param stays 이 항공에 연결된 숙소. 순위 순서.
   */
  static SearchResDTO.ResultFlight resultFlight(
      SearchFlightOffer flight, List<SearchResDTO.ResultStay> stays) {
    SearchFlightOffer.Leg inbound = flight.getInbound();
    ResultRanker.StayDates dates = stayDates(flight);
    return new SearchResDTO.ResultFlight(
        flight.getId(),
        flight.getResultRank(),
        flight.getTag(),
        flight.getFitText(),
        flight.getSource(),
        flight.getAirlineCode(),
        flight.getAirlineName(),
        flight.getCabinClass(),
        flight.getCheckedBags(),
        flight.getPassengerCount(),
        flight.getPriceKrw(),
        originalPrice(flight.getPriceAmount(), flight.getPriceCurrency()),
        flight.getPriceCurrency(),
        resultLeg(flight.getOutbound()),
        inbound == null ? null : resultLeg(inbound),
        dates == null ? null : dates.checkin(),
        dates == null ? null : dates.checkout(),
        dates == null ? null : dates.nights(),
        stays);
  }

  static SearchResDTO.ResultStay resultStay(SearchFlightStay link, SearchStayOffer stay) {
    return new SearchResDTO.ResultStay(
        stay.getId(),
        link.getStayRank(),
        link.getTag(),
        stay.getSource(),
        stay.getHotelId(),
        stay.getHotelName(),
        stay.getStars(),
        stay.getReviewScore() == null ? null : stay.getReviewScore().doubleValue(),
        stay.getReviewCount(),
        stay.getAddress(),
        stay.getLatitude(),
        stay.getLongitude(),
        stay.getPhotoUrl(),
        stay.getRoomType(),
        stay.getBoardType(),
        stay.getBoardName(),
        breakfastIncluded(stay),
        stay.getRefundable(),
        stay.getFreeCancelUntil(),
        stay.getCheckinDate(),
        stay.getCheckoutDate(),
        stay.getNights(),
        stay.getPriceKrw(),
        originalPrice(stay.getPriceAmount(), stay.getPriceCurrency()),
        stay.getPriceCurrency());
  }

  static SearchResDTO.Selection selection(SearchVersion version, SearchCombination combination) {
    return new SearchResDTO.Selection(
        combination.getFlightOfferId(),
        combination.getStayOfferId(),
        combination.getFlightAmount(),
        combination.getStayAmount(),
        combination.getTotalAmount(),
        budgetGap(version.getBudgetAmount(), combination.getTotalAmount()));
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

  private static SearchResDTO.ResultLeg resultLeg(SearchFlightOffer.Leg leg) {
    return new SearchResDTO.ResultLeg(
        flightNo(leg.flightNumbers()),
        leg.origin(),
        AirportNames.name(leg.origin()),
        leg.destination(),
        AirportNames.name(leg.destination()),
        leg.departingAt(),
        leg.arrivingAt(),
        leg.durationMinutes(),
        leg.stops());
  }

  private static SearchResDTO.FlightLeg leg(SearchFlightOffer.Leg leg) {
    return new SearchResDTO.FlightLeg(
        leg.origin(),
        leg.destination(),
        leg.departingAt(),
        leg.arrivingAt(),
        leg.durationMinutes(),
        leg.stops(),
        flightNo(leg.flightNumbers()));
  }

  /** 저장한 최소 단위 금액을 출처 통화의 소수 문자열로(예: 40140 USD → "401.40"). */
  private static String originalPrice(long amount, String currency) {
    return new Money(amount, currency).toDecimal().toPlainString();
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
    String boardType = stay.getBoardType();
    if (boardType != null && BREAKFAST_BOARDS.contains(boardType.toUpperCase(Locale.ROOT))) {
      return true;
    }
    String boardName = stay.getBoardName();
    if (boardName == null) {
      return false;
    }
    String lower = boardName.toLowerCase(Locale.ROOT);
    return lower.contains("breakfast") || boardName.contains("조식");
  }
}
