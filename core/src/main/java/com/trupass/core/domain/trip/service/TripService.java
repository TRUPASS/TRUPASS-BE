package com.trupass.core.domain.trip.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedItem;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedTrip;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.place.service.PlaceRecommendationService;
import com.trupass.core.domain.search.service.AirportNames;
import com.trupass.core.domain.trip.dto.TripResDTO;
import com.trupass.core.domain.trip.dto.TripResDTO.TripPhase;
import com.trupass.core.domain.trip.dto.TripResDTO.TripStatus;
import com.trupass.core.domain.trip.dto.TripResDTO.TripSummary;
import com.trupass.core.domain.trip.exception.TripErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * 내 여행. 예약이 끝난 주문을 다가오는 · 지난 여행으로 나누고, 여행마다 날짜별 일정과 결제 요약을 만든다. 여행 내용은 주문할 때 복사해 둔 값이라, 검색에서 조합을
 * 바꿔도 예약한 여행은 그대로다. 오늘은 한국 날짜로 본다.
 */
@Service
public class TripService {
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  private final CheckoutTripService checkoutTripService;
  private final PlaceRecommendationService placeRecommendationService;
  private final String appUrl;
  private final boolean testNotice;
  private final Clock clock;

  public TripService(
      CheckoutTripService checkoutTripService,
      PlaceRecommendationService placeRecommendationService,
      TrupassProperties properties,
      Clock clock) {
    this.checkoutTripService = checkoutTripService;
    this.placeRecommendationService = placeRecommendationService;
    this.appUrl = properties.documents().appUrl().strip();
    this.testNotice = properties.documents().testNotice();
    this.clock = clock;
  }

  /** 내 여행 목록. 여행 중인 여행은 다가오는 여행에 넣는다. 취소한 여행은 날짜와 상관없이 따로 준다. */
  public TripResDTO.MyTrips list(Long userId) {
    LocalDate today = today();
    List<BookedTrip> booked = checkoutTripService.booked(userId);
    List<TripSummary> trips =
        booked.stream().filter(b -> !b.cancelled()).map(b -> summary(b, today)).toList();
    return new TripResDTO.MyTrips(
        trips.stream()
            .filter(t -> t.phase() != TripPhase.PAST)
            .sorted(Comparator.comparing(TripSummary::startDate).thenComparing(TripSummary::tripId))
            .toList(),
        trips.stream()
            .filter(t -> t.phase() == TripPhase.PAST)
            .sorted(
                Comparator.comparing(TripSummary::endDate)
                    .thenComparing(TripSummary::tripId)
                    .reversed())
            .toList(),
        booked.stream()
            .filter(BookedTrip::cancelled)
            .sorted(
                Comparator.comparing((BookedTrip b) -> b.checkout().getCancelledAt()).reversed())
            .map(b -> summary(b, today))
            .toList());
  }

  /**
   * 여행 상세.
   *
   * @throws GeneralException 없거나 남의 여행이거나 예약이 끝나지 않았으면 {@code TRIP404_1}
   */
  public TripResDTO.TripDetail detail(Long userId, Long tripId) {
    BookedDetail detail =
        checkoutTripService
            .booked(userId, tripId)
            .orElseThrow(() -> new GeneralException(TripErrorCode.TRIP_NOT_FOUND));
    Checkout checkout = detail.booked().checkout();
    CheckoutTrip trip = detail.booked().trip();
    CheckoutTrip.Stay stay = trip.getStay();
    CheckoutTrip.Leg inbound = trip.getInbound();
    return new TripResDTO.TripDetail(
        summary(detail.booked(), today()),
        new TripResDTO.TripFlight(
            trip.getAirlineName(),
            trip.getCabinClass(),
            bookingNo(detail, OfferCategory.FLIGHT),
            leg(trip.getOutbound()),
            inbound == null ? null : leg(inbound)),
        new TripResDTO.TripStay(
            stay.hotelName(),
            stay.roomType(),
            stay.address(),
            stay.latitude(),
            stay.longitude(),
            stay.breakfastIncluded(),
            stay.checkIn(),
            stay.checkOut(),
            trip.getNights(),
            bookingNo(detail, OfferCategory.STAY)),
        TripSchedule.of(
            trip.getStartDate(),
            stay.checkIn(),
            stay.checkOut(),
            inbound == null ? null : inbound.departingAt().toLocalDate()),
        new TripResDTO.TripPlaces(
            checkout.getSearchId(),
            checkout.getSearchVersionNo(),
            placeRecommendationService.countForStay(
                trip.getSearchVersionId(), trip.getStayOfferId())),
        new TripResDTO.TripPayment(
            checkout.getTotalAmount(),
            checkout.getCurrency(),
            detail.items().stream()
                .map(i -> new TripResDTO.TripPaymentItem(i.category(), i.title(), i.amount()))
                .toList(),
            trip.getCardCompany(),
            trip.getCardLast4(),
            detail.paidAt()),
        detail.booked().cancellableOn(today()),
        cancellation(checkout));
  }

  /**
   * 여행 일정 캘린더 파일.
   *
   * @throws GeneralException 내 여행에 없으면 {@code TRIP404_1}, 확정된 여행이 아니면 {@code TRIP409_1}
   */
  public CalendarFile calendar(Long userId, Long tripId) {
    BookedTrip booked =
        checkoutTripService
            .booked(userId, tripId)
            .orElseThrow(() -> new GeneralException(TripErrorCode.TRIP_NOT_FOUND))
            .booked();
    if (status(booked) != TripStatus.CONFIRMED) {
      throw new GeneralException(TripErrorCode.CALENDAR_NOT_CONFIRMED);
    }
    return new CalendarFile(
        "trupass-" + booked.checkout().orderNo() + ".ics",
        TripCalendar.of(
            booked.trip(),
            testNotice,
            clock.instant(),
            appUrl.isEmpty() ? null : appUrl + "/trips/" + tripId));
  }

  public record CalendarFile(String fileName, String content) {}

  private static TripResDTO.@Nullable TripCancellation cancellation(Checkout checkout) {
    return checkout.getCancelledAt() == null
        ? null
        : new TripResDTO.TripCancellation(
            checkout.getCancelledAt(),
            checkout.getRefundedAmount(),
            checkout.getTotalAmount() - checkout.getRefundedAmount());
  }

  private LocalDate today() {
    return LocalDate.ofInstant(clock.instant(), SEOUL);
  }

  private static TripSummary summary(BookedTrip booked, LocalDate today) {
    Checkout checkout = booked.checkout();
    CheckoutTrip trip = booked.trip();
    TripPhase phase =
        today.isBefore(trip.getStartDate())
            ? TripPhase.UPCOMING
            : today.isAfter(trip.getEndDate()) ? TripPhase.PAST : TripPhase.ONGOING;
    return new TripSummary(
        checkout.getId(),
        checkout.orderNo(),
        trip.title(),
        status(booked),
        phase,
        Math.max(0, ChronoUnit.DAYS.between(today, trip.getStartDate())),
        trip.getDestinationName(),
        trip.getStartDate(),
        trip.getEndDate(),
        trip.getNights(),
        trip.getTravelerCount(),
        trip.getAirlineName(),
        trip.getStay().hotelName(),
        checkout.getTotalAmount(),
        checkout.getCurrency());
  }

  private static TripStatus status(BookedTrip booked) {
    return booked.underReview()
        ? TripStatus.UNDER_REVIEW
        : booked.cancelling()
            ? TripStatus.CANCELLING
            : booked.cancelled() ? TripStatus.CANCELLED : TripStatus.CONFIRMED;
  }

  private static @Nullable String bookingNo(BookedDetail detail, OfferCategory category) {
    return detail.items().stream()
        .filter(i -> i.category() == category)
        .map(BookedItem::bookingNo)
        .findFirst()
        .orElse(null);
  }

  private static TripResDTO.TripFlightLeg leg(CheckoutTrip.Leg leg) {
    return new TripResDTO.TripFlightLeg(
        leg.flightNo(),
        leg.origin(),
        AirportNames.nameOf(leg.origin()),
        leg.destination(),
        AirportNames.nameOf(leg.destination()),
        leg.departingAt(),
        leg.arrivingAt(),
        leg.durationMinutes(),
        leg.stops());
  }
}
