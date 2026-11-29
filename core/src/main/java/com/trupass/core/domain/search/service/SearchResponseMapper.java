package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.duffel.DuffelFlightSearchClient;
import com.trupass.core.domain.search.client.liteapi.LiteApiStaySearchClient;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchCondition;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** 검색 엔티티를 공개 API 응답으로 바꾼다. 상태를 바꾸지 않는다. */
final class SearchResponseMapper {
  /** LiteAPI 식사 코드 중 조식이 들어가는 것(BI 조식 포함, BB 조식, HB 반식, FB 전식, AI 올인클루시브). */
  private static final Set<String> BREAKFAST_BOARDS = Set.of("BI", "BB", "HB", "FB", "AI");

  /** 무료 취소 기한은 사용자가 보는 한국 시간으로 쓴다. */
  private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

  private static final DateTimeFormatter CANCEL_UNTIL =
      DateTimeFormatter.ofPattern("M월 d일 HH:mm", Locale.KOREAN);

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

  /**
   * 결과 화면의 항공 한 줄.
   *
   * @param stays 이 항공에 연결된 숙소. 순위 순서.
   */
  static SearchResDTO.OfferFlight offerFlight(
      SearchFlightOffer flight, List<SearchResDTO.OfferStay> stays) {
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
        List.of());
  }

  /**
   * 항공 하나를 펼쳤을 때의 숙소 한 줄.
   *
   * @param previousHotelIds 앞 버전 결과에 있던 호텔 id. 첫 검색이면 null이고, 그때 {@code isNew}도 null이다.
   */
  static SearchResDTO.OfferStay offerStay(
      SearchFlightStay link, SearchStayOffer stay, Set<String> previousHotelIds) {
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
        previousHotelIds == null ? null : !previousHotelIds.contains(stay.getHotelId()),
        tags(link.getTag()),
        List.of());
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
