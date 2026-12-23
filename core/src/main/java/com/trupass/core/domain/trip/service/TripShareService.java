package com.trupass.core.domain.trip.service;

import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.service.CheckoutTripService;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedDetail;
import com.trupass.core.domain.checkout.service.CheckoutTripService.BookedTrip;
import com.trupass.core.domain.trip.dto.TripResDTO;
import com.trupass.core.domain.trip.entity.TripShare;
import com.trupass.core.domain.trip.exception.TripErrorCode;
import com.trupass.core.domain.trip.repository.TripShareRepository;
import com.trupass.core.domain.user.event.UserWithdrawnEvent;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.config.TrupassProperties;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 여행 일정 공유 링크. 링크를 아는 사람은 로그인하지 않고 일정을 본다.
 *
 * <p>항공편 · 숙소 · 날짜만 보여 준다. 여행자 이름 · 인원 · 예약번호 · 금액 · 카드는 주지 않는다. 주인이 끊거나, 여행을 취소하거나, 탈퇴하거나, 여행이 끝나고
 * {@value #DAYS_AFTER_END}일이 지나면 열리지 않는다.
 */
@Service
public class TripShareService {

  /** 여행이 끝나는 날부터 이만큼 더 열린다. */
  static final int DAYS_AFTER_END = 7;

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final SecureRandom RANDOM = new SecureRandom();

  private final TripShareRepository repository;
  private final CheckoutTripService checkoutTripService;
  private final UserService userService;
  private final boolean testNotice;
  private final Clock clock;

  public TripShareService(
      TripShareRepository repository,
      CheckoutTripService checkoutTripService,
      UserService userService,
      TrupassProperties properties,
      Clock clock) {
    this.repository = repository;
    this.checkoutTripService = checkoutTripService;
    this.userService = userService;
    this.testNotice = properties.documents().testNotice();
    this.clock = clock;
  }

  /**
   * 공유 링크를 만든다. 이미 있으면 그 링크를 그대로 준다.
   *
   * @throws GeneralException 내 여행에 없으면 {@code TRIP404_1}, 확정된 여행이 아니거나 끝난 지 오래됐으면 {@code TRIP409_2}
   */
  @Transactional
  public TripResDTO.TripShareLink create(Long userId, Long tripId) {
    // 탈퇴와 겹치면 탈퇴가 이 링크까지 지우거나, 여기서 USER401_1로 끝난다.
    userService.lockActiveUser(userId);
    BookedTrip booked = owned(userId, tripId);
    if (!isOpen(booked)) {
      throw new GeneralException(TripErrorCode.NOT_SHAREABLE);
    }
    repository.create(tripId, userId, newToken(), clock.instant());
    return repository
        .findByCheckoutIdAndUserId(tripId, userId)
        .map(share -> link(share, booked))
        .orElseThrow();
  }

  /** 지금 열려 있는 공유 링크. 만들지 않았거나 닫혔으면 링크가 null이다. */
  @Transactional(readOnly = true)
  public TripResDTO.TripShareStatus find(Long userId, Long tripId) {
    BookedTrip booked = owned(userId, tripId);
    return new TripResDTO.TripShareStatus(
        repository
            .findByCheckoutIdAndUserId(tripId, userId)
            .filter(share -> isOpen(booked))
            .map(share -> link(share, booked))
            .orElse(null));
  }

  /** 공유를 끊는다. 이미 보낸 링크가 바로 닫힌다. 링크가 없어도 된다. */
  @Transactional
  public void revoke(Long userId, Long tripId) {
    owned(userId, tripId);
    repository.deleteOwned(tripId, userId);
  }

  /**
   * 링크로 일정을 본다. 로그인하지 않아도 된다.
   *
   * @throws GeneralException 링크가 없거나 닫혔으면 {@code TRIP404_2}. 둘을 구분해 알려 주지 않는다
   */
  @Transactional(readOnly = true)
  public TripResDTO.SharedTrip open(String token) {
    return repository
        .findByToken(token)
        .flatMap(share -> checkoutTripService.booked(share.getUserId(), share.getCheckoutId()))
        .map(BookedDetail::booked)
        .filter(this::isOpen)
        .map(booked -> shared(booked.trip()))
        .orElseThrow(() -> new GeneralException(TripErrorCode.SHARE_NOT_FOUND));
  }

  /** 탈퇴하면 그 회원이 만든 링크를 모두 끊는다. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void onUserWithdrawn(UserWithdrawnEvent event) {
    repository.deleteAllByUserId(event.userId());
  }

  private BookedTrip owned(Long userId, Long tripId) {
    return checkoutTripService
        .booked(userId, tripId)
        .orElseThrow(() -> new GeneralException(TripErrorCode.TRIP_NOT_FOUND))
        .booked();
  }

  private boolean isOpen(BookedTrip booked) {
    return booked.checkout().getStatus() == CheckoutStatus.COMPLETED
        && !LocalDate.ofInstant(clock.instant(), SEOUL).isAfter(lastDay(booked.trip()));
  }

  private static LocalDate lastDay(CheckoutTrip trip) {
    return trip.getEndDate().plusDays(DAYS_AFTER_END);
  }

  private static TripResDTO.TripShareLink link(TripShare share, BookedTrip booked) {
    return new TripResDTO.TripShareLink(share.getToken(), lastDay(booked.trip()));
  }

  private TripResDTO.SharedTrip shared(CheckoutTrip trip) {
    CheckoutTrip.Leg inbound = trip.getInbound();
    CheckoutTrip.Stay stay = trip.getStay();
    return new TripResDTO.SharedTrip(
        testNotice,
        trip.title(),
        trip.getDestinationName(),
        trip.getStartDate(),
        trip.getEndDate(),
        trip.getNights(),
        new TripResDTO.SharedFlight(
            trip.getAirlineName(),
            TripService.leg(trip.getOutbound()),
            inbound == null ? null : TripService.leg(inbound)),
        new TripResDTO.SharedStay(
            stay.hotelName(),
            stay.address(),
            stay.latitude(),
            stay.longitude(),
            stay.checkIn(),
            stay.checkOut()),
        TripSchedule.of(
            trip.getStartDate(),
            stay.checkIn(),
            stay.checkOut(),
            inbound == null ? null : inbound.departingAt().toLocalDate()));
  }

  private static String newToken() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
