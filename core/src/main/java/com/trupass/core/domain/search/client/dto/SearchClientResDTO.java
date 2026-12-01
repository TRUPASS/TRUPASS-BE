package com.trupass.core.domain.search.client.dto;

import com.trupass.core.global.common.Money;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 검색 client가 돌려주는 offer. 소스와 상관없는 모양이다. 금액은 소스가 준 통화 그대로 두고, 원화 환산은 service가 한다.
 *
 * <p>가격으로 바로 예약할 수는 없다. Duffel 테스트 모드·LiteAPI 샌드박스는 테스트 요금이라 실제 판매가가 아니고, Kiwi.com·마이리얼트립은 조회 시점의
 * 참고 가격이다. Ignav·Google Hotels(SerpApi)는 실제 판매처의 조회 시점 참고 가격이다.
 */
public final class SearchClientResDTO {
  private SearchClientResDTO() {}

  /**
   * 왕복 항공 offer 하나.
   *
   * @param source 어느 소스에서 왔는지(예: {@code DUFFEL_TEST}).
   * @param price 전체 인원 합계.
   * @param expiresAt 이 시각이 지나면 소스에서 offer가 사라진다. 주지 않는 소스면 {@code null}.
   * @param slices 가는 편, 오는 편 순서.
   * @param checkedBags 1인 위탁 수하물 개수. 구간마다 다르면 가장 적은 값. 모르면 {@code null}.
   * @param fetchedAt 공급사가 요금을 조회한 시각. 모르면 null이고, 그때는 검색 시각을 쓴다.
   */
  public record FlightOffer(
      String source,
      String offerId,
      String ownerCode,
      String ownerName,
      Money price,
      Instant expiresAt,
      List<FlightSlice> slices,
      Integer checkedBags,
      Instant fetchedAt) {

    /** 조회 시각을 모를 때. {@code fetchedAt}은 null이다. */
    public FlightOffer(
        String source,
        String offerId,
        String ownerCode,
        String ownerName,
        Money price,
        Instant expiresAt,
        List<FlightSlice> slices,
        Integer checkedBags) {
      this(source, offerId, ownerCode, ownerName, price, expiresAt, slices, checkedBags, null);
    }

    /** 조회 시각만 바꾼 사본. */
    public FlightOffer withFetchedAt(Instant at) {
      return new FlightOffer(
          source, offerId, ownerCode, ownerName, price, expiresAt, slices, checkedBags, at);
    }

    /**
     * 화면에 보여 줄 항공사. 가는 편 첫 구간의 운항 항공사 → 편명 항공사 → 판매 항공사({@code owner}) 순으로 고른다.
     *
     * <p>판매 항공사는 표 값을 받는 회사라 실제로 타는 비행기와 다를 수 있다(예: Hahn Air가 파는 제주항공 편). Duffel 표시 규칙도 운항·편명 항공사를
     * 보여 주라고 한다. 코드가 판매 항공사와 같으면 이름은 판매 항공사 이름을 쓴다.
     */
    public Carrier displayCarrier() {
      FlightSegment first =
          slices == null || slices.isEmpty() || slices.get(0).segments().isEmpty()
              ? null
              : slices.get(0).segments().get(0);
      if (first != null && hasText(first.operatingCarrierCode())) {
        return carrier(first.operatingCarrierCode(), first.operatingCarrierName());
      }
      if (first != null && hasText(first.carrierCode())) {
        return carrier(first.carrierCode(), first.carrierName());
      }
      return new Carrier(ownerCode, ownerName);
    }

    private Carrier carrier(String code, String name) {
      if (code.equals(ownerCode) && hasText(ownerName)) {
        return new Carrier(code, ownerName);
      }
      return new Carrier(code, hasText(name) ? name : code);
    }

    private static boolean hasText(String value) {
      return value != null && !value.isBlank();
    }
  }

  /** 항공사 코드(IATA 2자)와 이름. */
  public record Carrier(String code, String name) {}

  /**
   * 편도 하나.
   *
   * @param departingAt 출발 공항 현지 시각(오프셋 없음).
   */
  public record FlightSlice(
      String originAirport,
      String destinationAirport,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt,
      Duration duration,
      List<FlightSegment> segments) {

    /** 경유 횟수. 직항이면 0. */
    public int stops() {
      return Math.max(0, segments.size() - 1);
    }
  }

  /**
   * 실제로 타는 비행기 하나.
   *
   * @param flightNumber 편명 항공사 코드 + 편명(예: {@code NH862}).
   * @param carrierCode 편명 항공사(marketing carrier) 코드.
   * @param carrierName 편명 항공사 이름.
   * @param operatingCarrierCode 운항 항공사 코드. 소스가 주지 않으면 {@code null}이고, 그때는 편명 항공사가 운항한다고 본다.
   * @param operatingCarrierName 운항 항공사 이름. 모르면 {@code null}.
   */
  public record FlightSegment(
      String flightNumber,
      String carrierCode,
      String carrierName,
      String operatingCarrierCode,
      String operatingCarrierName,
      String originAirport,
      String destinationAirport,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt) {

    /** 운항 항공사를 모를 때. 편명 항공사 코드는 편명 앞 두 글자로 둔다. */
    public FlightSegment(
        String flightNumber,
        String carrierName,
        String originAirport,
        String destinationAirport,
        LocalDateTime departingAt,
        LocalDateTime arrivingAt) {
      this(
          flightNumber,
          flightNumber != null && flightNumber.length() > 2 ? flightNumber.substring(0, 2) : null,
          carrierName,
          null,
          null,
          originAirport,
          destinationAirport,
          departingAt,
          arrivingAt);
    }

    /** 실제로 비행기를 띄우는 항공사 코드. 운항 항공사를 모르면 편명 항공사 코드다. */
    public String operatorCode() {
      return operatingCarrierCode != null && !operatingCarrierCode.isBlank()
          ? operatingCarrierCode
          : carrierCode;
    }
  }

  /**
   * 숙소 offer 하나(호텔 + 가장 싼 객실).
   *
   * @param offerId 소스의 객실 요금 id. LiteAPI는 1,000자가 넘는다.
   * @param stars 성급 1–5. 모르면 {@code null}.
   * @param reviewScore 리뷰 점수 0–10. 모르면 {@code null}.
   * @param boardType 식사 코드({@code RO} 객실만, {@code BI} 조식 포함 등).
   * @param taxesIncluded 세금·수수료가 {@code price}에 모두 들어 있는지.
   * @param price 숙박 전체 기간, 전체 인원 합계.
   * @param photoUrl 대표 사진 주소. 없으면 {@code null}.
   * @param refundable 환불 가능한지. null이면 공급사가 알려 주지 않았다.
   * @param freeCancelUntil 이 시각까지 취소하면 전액 환불. 환불 불가이거나 모르면 {@code null}.
   * @param fetchedAt 공급사가 요금을 조회한 시각. 모르면 null이고, 그때는 검색 시각을 쓴다.
   */
  public record StayOffer(
      String source,
      String hotelId,
      String offerId,
      String name,
      Integer stars,
      Double reviewScore,
      Integer reviewCount,
      String address,
      Double latitude,
      Double longitude,
      String roomName,
      String boardType,
      String boardName,
      Boolean refundable,
      boolean taxesIncluded,
      Money price,
      String photoUrl,
      Instant freeCancelUntil,
      Instant fetchedAt) {

    /** 조회 시각을 모를 때. {@code fetchedAt}은 null이다. */
    public StayOffer(
        String source,
        String hotelId,
        String offerId,
        String name,
        Integer stars,
        Double reviewScore,
        Integer reviewCount,
        String address,
        Double latitude,
        Double longitude,
        String roomName,
        String boardType,
        String boardName,
        Boolean refundable,
        boolean taxesIncluded,
        Money price,
        String photoUrl,
        Instant freeCancelUntil) {
      this(
          source,
          hotelId,
          offerId,
          name,
          stars,
          reviewScore,
          reviewCount,
          address,
          latitude,
          longitude,
          roomName,
          boardType,
          boardName,
          refundable,
          taxesIncluded,
          price,
          photoUrl,
          freeCancelUntil,
          null);
    }

    /** 조회 시각만 바꾼 사본. */
    public StayOffer withFetchedAt(Instant at) {
      return new StayOffer(
          source,
          hotelId,
          offerId,
          name,
          stars,
          reviewScore,
          reviewCount,
          address,
          latitude,
          longitude,
          roomName,
          boardType,
          boardName,
          refundable,
          taxesIncluded,
          price,
          photoUrl,
          freeCancelUntil,
          at);
    }
  }

  /**
   * 이름으로 찾은 숙소 위치.
   *
   * @param address 공급사가 준 주소. 없으면 null.
   * @param name 공급사가 찾은 장소 이름. 없으면 null.
   */
  public record StayLocation(double latitude, double longitude, String address, String name) {}
}
