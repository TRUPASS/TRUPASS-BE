package com.trupass.core.domain.trip.dto;

import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class TripResDTO {
  private TripResDTO() {}

  @Schema(description = "내 여행")
  public record MyTrips(
      @Schema(description = "다가오는 여행과 여행 중인 여행. 출발이 빠른 순") List<TripSummary> upcoming,
      @Schema(description = "지난 여행. 최근에 다녀온 순") List<TripSummary> past,
      @Schema(description = "취소한 여행(status = CANCELLED). 최근에 취소한 순") List<TripSummary> cancelled) {}

  /** 여행이 언제인가(한국 날짜 기준). */
  public enum TripPhase {
    UPCOMING,
    ONGOING,
    PAST
  }

  /** 예약 상태. */
  public enum TripStatus {
    /** 예약 확정 */
    CONFIRMED,
    /** 결제가 결제사에서 취소됐거나 예약 취소를 끝내지 못해 운영자가 확인 중 */
    UNDER_REVIEW,
    /** 취소하는 중 */
    CANCELLING,
    /** 취소했고 환불까지 끝남 */
    CANCELLED
  }

  @Schema(description = "여행 한 건 요약")
  public record TripSummary(
      @Schema(description = "여행 ID. 주문 ID(checkoutId)와 같다") Long tripId,
      @Schema(description = "주문번호", example = "TP-20261110-0417") String orderNo,
      @Schema(description = "제목", example = "도쿄 3박 4일") String title,
      TripStatus status,
      TripPhase phase,
      @Schema(description = "출발까지 남은 날. 출발일이 오늘이거나 지났으면 0", example = "38") long daysUntilDeparture,
      @Schema(description = "도착 도시 이름", nullable = true, example = "도쿄")
          @Nullable String destinationName,
      @Schema(description = "가는 편이 출발하는 날") LocalDate startDate,
      @Schema(description = "여행이 끝나는 날(오는 편 도착일. 편도면 체크아웃 날)") LocalDate endDate,
      @Schema(description = "숙박 수") int nights,
      int travelerCount,
      String airlineName,
      String hotelName,
      long totalAmount,
      String currency) {}

  @Schema(description = "여행 상세")
  public record TripDetail(
      TripSummary summary,
      TripFlight flight,
      TripStay stay,
      @Schema(description = "날짜별 일정. 날짜 순") List<TripDay> schedule,
      TripPlaces places,
      TripPayment payment,
      @Schema(description = "지금 취소할 수 있는지. true면 GET /checkouts/{tripId}/cancellation 으로 환불 금액을 본다")
          boolean cancellable,
      @Schema(description = "취소한 여행의 환불. 취소가 끝나지 않았으면 null", nullable = true)
          @Nullable TripCancellation cancellation) {}

  @Schema(description = "취소와 환불")
  public record TripCancellation(
      @Schema(description = "취소가 끝난 시각") Instant cancelledAt,
      @Schema(description = "카드로 돌려준 금액") long refundedAmount,
      @Schema(description = "판매자 취소 수수료") long feeAmount) {}

  @Schema(description = "항공. 시각은 공항 현지 시각이다")
  public record TripFlight(
      String airlineName,
      String cabinClass,
      @Schema(description = "항공 예약번호", nullable = true) @Nullable String bookingNo,
      TripFlightLeg outbound,
      @Schema(description = "오는 편. 편도면 null", nullable = true) @Nullable TripFlightLeg inbound) {}

  @Schema(description = "항공 한 구간")
  public record TripFlightLeg(
      @Schema(description = "편명. 경유면 쉼표로 잇는다", nullable = true, example = "KE 703")
          @Nullable String flightNo,
      @Schema(example = "ICN") String origin,
      @Schema(description = "공항 이름. 모르면 null", nullable = true, example = "인천")
          @Nullable String originName,
      @Schema(example = "NRT") String destination,
      @Schema(nullable = true, example = "나리타") @Nullable String destinationName,
      LocalDateTime departingAt,
      LocalDateTime arrivingAt,
      @Schema(nullable = true) @Nullable Integer durationMinutes,
      int stops) {}

  @Schema(description = "숙소")
  public record TripStay(
      String hotelName,
      @Schema(nullable = true) @Nullable String roomType,
      @Schema(nullable = true) @Nullable String address,
      @Schema(description = "숙소 공급사가 준 위도. 주지 않았으면 null", nullable = true)
          @Nullable Double latitude,
      @Schema(nullable = true) @Nullable Double longitude,
      boolean breakfastIncluded,
      LocalDate checkIn,
      LocalDate checkOut,
      int nights,
      @Schema(description = "숙소 예약번호", nullable = true) @Nullable String bookingNo) {}

  /** 일정 한 줄의 종류. */
  public enum TripScheduleType {
    OUTBOUND_FLIGHT,
    CHECK_IN,
    /** 자유 일정. 체크인 다음 날부터 체크아웃 전날까지 */
    FREE,
    CHECK_OUT,
    INBOUND_FLIGHT
  }

  @Schema(description = "하루 일정. 자유 일정은 이어진 날을 하나로 묶는다")
  public record TripDay(
      LocalDate date,
      @Schema(description = "묶은 마지막 날. 하루면 date와 같다") LocalDate endDate,
      @Schema(description = "일정. 시간 순. 자세한 값은 flight · stay · places에서 읽는다")
          List<TripScheduleType> items) {}

  @Schema(description = "숙소 주변 추천 장소. GET /searches/{searchId}/versions/{versionNo}/places로 연다")
  public record TripPlaces(
      Long searchId,
      int versionNo,
      @Schema(description = "예약한 숙소로 받은 추천 장소 수. 추천을 받지 않았거나 다른 숙소로 받았으면 0") int count) {}

  @Schema(description = "결제 요약")
  public record TripPayment(
      long totalAmount,
      String currency,
      List<TripPaymentItem> items,
      String cardCompany,
      String cardLast4,
      @Schema(description = "결제한 시각", nullable = true) @Nullable Instant paidAt) {}

  @Schema(description = "결제 항목")
  public record TripPaymentItem(OfferCategory category, String title, long amount) {}

  @Schema(description = "여행의 공유 상태")
  public record TripShareStatus(
      @Schema(description = "지금 열려 있는 링크. 만들지 않았거나 닫혔으면 null", nullable = true)
          @Nullable TripShareLink link) {}

  @Schema(description = "일정 공유 링크")
  public record TripShareLink(
      @Schema(description = "공유 화면 주소에 넣을 값. GET /shared-trips/{token} 으로 일정을 읽는다") String token,
      @Schema(description = "이 날(한국 날짜)까지 열린다") LocalDate openUntil) {}

  @Schema(description = "공유받은 일정. 여행자 이름 · 인원 · 예약번호 · 금액은 없다")
  public record SharedTrip(
      @Schema(description = "실제 항공권 · 숙소 예약이 아니면 true. 화면에 알려야 한다") boolean testBooking,
      @Schema(example = "도쿄 3박 4일") String title,
      @Schema(example = "도쿄") String destinationName,
      LocalDate startDate,
      LocalDate endDate,
      int nights,
      SharedFlight flight,
      SharedStay stay,
      @Schema(description = "날짜별 일정. 날짜 순") List<TripDay> schedule) {}

  @Schema(description = "항공. 시각은 공항 현지 시각이다")
  public record SharedFlight(
      String airlineName,
      TripFlightLeg outbound,
      @Schema(description = "오는 편. 편도면 null", nullable = true) @Nullable TripFlightLeg inbound) {}

  @Schema(description = "숙소")
  public record SharedStay(
      String hotelName,
      @Schema(nullable = true) @Nullable String address,
      @Schema(nullable = true) @Nullable Double latitude,
      @Schema(nullable = true) @Nullable Double longitude,
      LocalDate checkIn,
      LocalDate checkOut) {}
}
