package com.trupass.core.domain.search.client.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.jspecify.annotations.Nullable;

/** 검색 client에 넘기는 조건. 소스마다 다른 요청 형식은 구현체가 바꾼다. */
public final class SearchClientReqDTO {
  private SearchClientReqDTO() {}

  /**
   * 왕복 항공 검색 조건.
   *
   * @param originCityCode IATA 도시 코드(예: {@code SEL}). 공항 코드를 넣어도 된다.
   * @param departureTimeFrom 가는 편 출발 시각 범위 시작. {@code null}이면 제한 없음.
   * @param maxConnections 편도당 최대 경유 횟수.
   * @param requestedDates 사용자가 요청한 날짜 그대로인 조회면 true다. 유료 공급사는 true일 때만 실제로 부르고, 넓힌 날짜·추가 숙소 조회는 캐시만
   *     본다.
   * @param freshSince 이보다 먼저 저장한 응답은 다시 쓰지 않는다. {@code null}이면 공급사의 유효기간만 본다.
   */
  public record Flight(
      String originCityCode,
      String destinationCityCode,
      LocalDate departureDate,
      LocalDate returnDate,
      int adults,
      LocalTime departureTimeFrom,
      LocalTime departureTimeTo,
      int maxConnections,
      boolean requestedDates,
      @Nullable Instant freshSince) {

    public Flight(
        String originCityCode,
        String destinationCityCode,
        LocalDate departureDate,
        LocalDate returnDate,
        int adults,
        LocalTime departureTimeFrom,
        LocalTime departureTimeTo,
        int maxConnections,
        boolean requestedDates) {
      this(
          originCityCode,
          destinationCityCode,
          departureDate,
          returnDate,
          adults,
          departureTimeFrom,
          departureTimeTo,
          maxConnections,
          requestedDates,
          null);
    }

    /** 요청한 날짜인지 따지지 않는 조회. {@code requestedDates}는 false다. */
    public Flight(
        String originCityCode,
        String destinationCityCode,
        LocalDate departureDate,
        LocalDate returnDate,
        int adults,
        LocalTime departureTimeFrom,
        LocalTime departureTimeTo,
        int maxConnections) {
      this(
          originCityCode,
          destinationCityCode,
          departureDate,
          returnDate,
          adults,
          departureTimeFrom,
          departureTimeTo,
          maxConnections,
          false);
    }
  }

  /**
   * 숙소 검색 조건.
   *
   * @param countryCode ISO 3166-1 alpha-2(예: {@code JP}).
   * @param minReviewScore 리뷰 점수 하한(0–10). {@code null}이면 제한 없음.
   * @param requestedDates 사용자가 요청한 날짜 그대로인 조회면 true다. 유료 공급사는 true일 때만 실제로 부르고, 넓힌 날짜·추가 숙소 조회는 캐시만
   *     본다.
   * @param freshSince 이보다 먼저 저장한 응답은 다시 쓰지 않는다. {@code null}이면 공급사의 유효기간만 본다.
   */
  public record Stay(
      String cityName,
      String countryCode,
      LocalDate checkin,
      LocalDate checkout,
      int adults,
      Double minReviewScore,
      int limit,
      boolean requestedDates,
      @Nullable Instant freshSince) {

    public Stay(
        String cityName,
        String countryCode,
        LocalDate checkin,
        LocalDate checkout,
        int adults,
        Double minReviewScore,
        int limit,
        boolean requestedDates) {
      this(
          cityName,
          countryCode,
          checkin,
          checkout,
          adults,
          minReviewScore,
          limit,
          requestedDates,
          null);
    }

    /** 요청한 날짜인지 따지지 않는 조회. {@code requestedDates}는 false다. */
    public Stay(
        String cityName,
        String countryCode,
        LocalDate checkin,
        LocalDate checkout,
        int adults,
        Double minReviewScore,
        int limit) {
      this(cityName, countryCode, checkin, checkout, adults, minReviewScore, limit, false);
    }
  }
}
