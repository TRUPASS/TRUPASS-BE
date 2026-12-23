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
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 예약이 끝난 주문을 내 여행에 준다. 진행 중 · 되돌린 주문은 여행이 아니라 주문 진행 상태로 본다. */
@Service
@Transactional(readOnly = true)
public class CheckoutTripService {

  /** 예약한 여행. */
  public record BookedTrip(Checkout checkout, CheckoutTrip trip) {
    /** 완료된 뒤 결제가 밖에서 취소돼 운영자가 확인 중인가. */
    public boolean underReview() {
      return checkout.getStatus() == CheckoutStatus.NEEDS_MANUAL_REVIEW;
    }
  }

  /** 예약한 항목. {@code bookingNo}는 판매자가 준 예약번호. */
  public record BookedItem(
      OfferCategory category, String title, long amount, @Nullable String bookingNo) {}

  /** 예약한 여행 하나의 항목과 결제 시각. */
  public record BookedDetail(BookedTrip booked, List<BookedItem> items, @Nullable Instant paidAt) {}

  /** 예약한 여행자의 이름. {@code familyName} · {@code givenName}은 여권의 영문 이름이다. */
  public record BookedTraveler(@Nullable String nameKo, String familyName, String givenName) {}

  private final CheckoutTripRepository tripRepository;
  private final CheckoutItemRepository itemRepository;
  private final CheckoutStepRepository stepRepository;
  private final CheckoutTravelerRepository travelerRepository;

  public CheckoutTripService(
      CheckoutTripRepository tripRepository,
      CheckoutItemRepository itemRepository,
      CheckoutStepRepository stepRepository,
      CheckoutTravelerRepository travelerRepository) {
    this.tripRepository = tripRepository;
    this.itemRepository = itemRepository;
    this.stepRepository = stepRepository;
    this.travelerRepository = travelerRepository;
  }

  /** 예약이 끝난 내 여행 전부. 순서는 부르는 쪽이 정한다. */
  public List<BookedTrip> booked(Long userId) {
    return tripRepository
        .findBooked(
            userId,
            CheckoutStatus.COMPLETED,
            CheckoutStatus.NEEDS_MANUAL_REVIEW,
            CheckoutErrorCode.PAYMENT_CANCELLED_OUTSIDE.getCode())
        .stream()
        .map(b -> new BookedTrip(b.checkout(), b.trip()))
        .toList();
  }

  /** 내 여행 하나. 없거나 남의 것이거나 예약이 끝나지 않았으면 비어 있다. */
  public Optional<BookedDetail> booked(Long userId, Long checkoutId) {
    return tripRepository
        .findBooked(
            userId,
            checkoutId,
            CheckoutStatus.COMPLETED,
            CheckoutStatus.NEEDS_MANUAL_REVIEW,
            CheckoutErrorCode.PAYMENT_CANCELLED_OUTSIDE.getCode())
        .map(b -> detail(new BookedTrip(b.checkout(), b.trip())));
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
                    item.getCategory(), item.getTitle(), item.getAmount(), bookingNo(steps, item)))
            .toList();
    Instant paidAt =
        steps.stream()
            .filter(s -> s.getType() == CheckoutStepType.COLLECT)
            .map(CheckoutStep::getUpdatedAt)
            .findFirst()
            .orElse(null);
    return new BookedDetail(booked, items, paidAt);
  }

  private static @Nullable String bookingNo(List<CheckoutStep> steps, CheckoutItem item) {
    return steps.stream()
        .filter(s -> s.getType() == CheckoutStepType.CONFIRM && item.getId().equals(s.getItemId()))
        .map(CheckoutStep::getExternalId)
        .findFirst()
        .orElse(null);
  }
}
