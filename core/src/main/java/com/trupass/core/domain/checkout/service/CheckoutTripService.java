package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutItem;
import com.trupass.core.domain.checkout.entity.CheckoutStep;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.repository.CheckoutItemRepository;
import com.trupass.core.domain.checkout.repository.CheckoutStepRepository;
import com.trupass.core.domain.checkout.repository.CheckoutTravelerRepository;
import com.trupass.core.domain.checkout.repository.CheckoutTripRepository;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.search.service.CityCatalog;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 예약이 끝난 주문을 내 여행에 준다. 진행 중 · 되돌린 주문은 여행이 아니라 주문 진행 상태로 본다. */
@Service
@Transactional(readOnly = true)
public class CheckoutTripService {

  /** 예약한 여행. */
  public record BookedTrip(Checkout checkout, CheckoutTrip trip) {
    /** 완료된 뒤 결제가 밖에서 취소됐거나 취소를 끝내지 못해 운영자가 확인 중인가. */
    public boolean underReview() {
      return checkout.getStatus() == CheckoutStatus.NEEDS_MANUAL_REVIEW;
    }

    /** 사용자가 취소하는 중인가. */
    public boolean cancelling() {
      return checkout.getStatus() == CheckoutStatus.CANCELLING;
    }

    /** 사용자가 취소했고 환불까지 끝났는가. */
    public boolean cancelled() {
      return checkout.getStatus() == CheckoutStatus.CANCELLED;
    }

    /** 그날(한국 날짜) 취소를 요청할 수 있는가. */
    public boolean cancellableOn(LocalDate today) {
      return checkout.getStatus() == CheckoutStatus.COMPLETED && trip.cancellableOn(today);
    }
  }

  /**
   * 예약한 항목.
   *
   * @param bookingNo 판매자가 준 예약번호
   * @param refundedAmount 취소하며 판매자가 돌려준 금액. 취소하지 않았으면 null
   */
  public record BookedItem(
      OfferCategory category,
      String title,
      long amount,
      @Nullable String bookingNo,
      @Nullable Long refundedAmount) {}

  /** 예약한 여행 하나의 항목과 결제 시각. */
  public record BookedDetail(BookedTrip booked, List<BookedItem> items, @Nullable Instant paidAt) {}

  /** 예약한 여행자의 이름. {@code familyName} · {@code givenName}은 여권의 영문 이름이다. */
  public record BookedTraveler(@Nullable String nameKo, String familyName, String givenName) {}

  private static final Set<CheckoutStatus> BOOKED =
      EnumSet.of(CheckoutStatus.COMPLETED, CheckoutStatus.CANCELLING, CheckoutStatus.CANCELLED);

  /** 예약이 끝난 뒤에 사람이 확인하게 된 까닭. 예약 전에 멈춘 주문은 여행이 아니다. */
  private static final Set<String> AFTER_BOOKED =
      Set.of(
          CheckoutErrorCode.PAYMENT_CANCELLED_OUTSIDE.getCode(),
          CheckoutErrorCode.CANCEL_INCOMPLETE.getCode());

  private final CheckoutTripRepository tripRepository;
  private final CheckoutItemRepository itemRepository;
  private final CheckoutStepRepository stepRepository;
  private final CheckoutTravelerRepository travelerRepository;
  private final CityCatalog cities;

  public CheckoutTripService(
      CheckoutTripRepository tripRepository,
      CheckoutItemRepository itemRepository,
      CheckoutStepRepository stepRepository,
      CheckoutTravelerRepository travelerRepository,
      CityCatalog cities) {
    this.tripRepository = tripRepository;
    this.itemRepository = itemRepository;
    this.stepRepository = stepRepository;
    this.travelerRepository = travelerRepository;
    this.cities = cities;
  }

  /** 내 여행에 나오는 주문인가(예약이 끝난 적이 있는가). */
  static boolean isBooked(Checkout checkout) {
    return BOOKED.contains(checkout.getStatus())
        || (checkout.getStatus() == CheckoutStatus.NEEDS_MANUAL_REVIEW
            && checkout.getFailureCode() != null
            && AFTER_BOOKED.contains(checkout.getFailureCode()));
  }

  /** 예약이 끝난 내 여행 전부. 순서는 부르는 쪽이 정한다. */
  public List<BookedTrip> booked(Long userId) {
    return tripRepository
        .findBooked(userId, BOOKED, CheckoutStatus.NEEDS_MANUAL_REVIEW, AFTER_BOOKED)
        .stream()
        .map(b -> new BookedTrip(b.checkout(), b.trip()))
        .toList();
  }

  /** {@code first}부터 {@code last}까지와 하루라도 겹치는 내 여행이 있는가. 취소가 끝난 여행은 빼고, 취소하거나 확인하는 중인 여행은 넣는다. */
  public boolean hasBookedBetween(Long userId, LocalDate first, LocalDate last) {
    return booked(userId).stream()
        .filter(booked -> !booked.cancelled())
        .map(BookedTrip::trip)
        .anyMatch(trip -> !trip.getStartDate().isAfter(last) && !trip.getEndDate().isBefore(first));
  }

  /** 아직 승인하지 않은 이 주문의 여행이 이미 확정된 내 여행과 하루라도 겹치는가. */
  public boolean overlapsBooked(Long userId, Long checkoutId) {
    CheckoutTrip trip = tripRepository.findById(checkoutId).orElseThrow();
    return hasBookedBetween(userId, trip.getStartDate(), trip.getEndDate());
  }

  /** 내 여행 하나. 없거나 남의 것이거나 예약이 끝나지 않았으면 비어 있다. */
  public Optional<BookedDetail> booked(Long userId, Long checkoutId) {
    return tripRepository
        .findBooked(userId, checkoutId, BOOKED, CheckoutStatus.NEEDS_MANUAL_REVIEW, AFTER_BOOKED)
        .map(b -> detail(new BookedTrip(b.checkout(), b.trip())));
  }

  /** {@code first}부터 {@code last}까지 떠나는 확정된 여행. 취소했거나 확인 중인 여행은 빠진다. */
  public List<BookedTrip> departing(LocalDate first, LocalDate last) {
    return tripRepository.findDeparting(CheckoutStatus.COMPLETED, first, last).stream()
        .map(b -> new BookedTrip(b.checkout(), b.trip()))
        .toList();
  }

  /**
   * 입국일부터 {@value CheckoutDraftService#PASSPORT_SAFE_MONTHS}개월 안에 만료되는 여권을 쓰는 여행자가 있는가. 한국으로 오는 여행은
   * 보지 않는다. 주문할 때의 여권을 본다.
   */
  public boolean passportExpiring(CheckoutTrip trip) {
    boolean toKorea =
        cities
            .byCode(trip.getDestinationCityCode())
            .filter(city -> city.countryCode().equals("KR"))
            .isPresent();
    LocalDate safeUntil =
        trip.getOutbound()
            .arrivingAt()
            .toLocalDate()
            .plusMonths(CheckoutDraftService.PASSPORT_SAFE_MONTHS);
    return !toKorea
        && travelerRepository.existsByCheckoutIdAndPassportExpiresOnBefore(
            trip.getCheckoutId(), safeUntil);
  }

  /** 그 주문의 여행자 이름. 고른 순서다. 내 주문인지는 {@link #booked(Long, Long)}로 먼저 확인한다. */
  public List<BookedTraveler> travelers(Long checkoutId) {
    return travelerRepository.findNames(checkoutId).stream()
        .map(n -> new BookedTraveler(n.nameKo(), n.familyName(), n.givenName()))
        .toList();
  }

  private BookedDetail detail(BookedTrip booked) {
    Long checkoutId = booked.checkout().getId();
    List<CheckoutStep> steps = stepRepository.findByCheckoutIdOrderBySeqAsc(checkoutId);
    List<BookedItem> items =
        itemRepository.findByCheckoutIdOrderBySeqAsc(checkoutId).stream()
            .map(item ->
                new BookedItem(
                    item.getCategory(),
                    item.getTitle(),
                    item.getAmount(),
                    bookingNo(steps, item),
                    item.getRefundedAmount()))
            .toList();
    Instant paidAt =
        steps.stream()
            .filter(s -> s.getType() == CheckoutStepType.COLLECT)
            .map(CheckoutStep::getUpdatedAt)
            .findFirst()
            .orElse(null);
    return new BookedDetail(booked, items, paidAt);
  }

  /** 여행자가 쓰는 예약번호. 판매자가 따로 준 것이 없으면 판매자 쪽 번호다. */
  private static @Nullable String bookingNo(List<CheckoutStep> steps, CheckoutItem item) {
    if (item.getBookingReference() != null) {
      return item.getBookingReference();
    }
    return steps.stream()
        .filter(s -> s.getType() == CheckoutStepType.CONFIRM && item.getId().equals(s.getItemId()))
        .map(CheckoutStep::getExternalId)
        .findFirst()
        .orElse(null);
  }
}
