package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.dto.PriceWatchReqDTO;
import com.trupass.core.domain.autopayment.dto.PriceWatchResDTO;
import com.trupass.core.domain.autopayment.entity.PriceWatch;
import com.trupass.core.domain.autopayment.entity.PriceWatchSchedule;
import com.trupass.core.domain.autopayment.entity.enums.PriceWatchStatus;
import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.checkout.service.CheckoutDraftService;
import com.trupass.core.domain.mandate.service.MandateAuthorizationService;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.domain.search.service.SearchWatchService;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.traveler.service.TravelerService;
import com.trupass.core.domain.traveler.service.TravelerSnapshot;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 조건부 자동 결제를 걸고, 보고, 멈춘다. */
@Service
public class PriceWatchService {
  private static final int MAX_CANCEL_TRIES = 3;

  private final PriceWatchStore store;
  private final AutoPaymentStore autoPayments;
  private final PriceWatchPolicy policy;
  private final AutoPaymentReservationService reservationService;
  private final UserService userService;
  private final TravelerService travelerService;
  private final MandateAuthorizationService mandateAuthorizationService;
  private final SearchWatchService searchWatchService;
  private final SearchQueryService searchQueryService;
  private final TransactionTemplate transaction;
  private final Clock clock;

  PriceWatchService(
      PriceWatchStore store,
      AutoPaymentStore autoPayments,
      PriceWatchPolicy policy,
      AutoPaymentReservationService reservationService,
      UserService userService,
      TravelerService travelerService,
      MandateAuthorizationService mandateAuthorizationService,
      SearchWatchService searchWatchService,
      SearchQueryService searchQueryService,
      TransactionTemplate transaction,
      Clock clock) {
    this.store = store;
    this.autoPayments = autoPayments;
    this.policy = policy;
    this.reservationService = reservationService;
    this.userService = userService;
    this.travelerService = travelerService;
    this.mandateAuthorizationService = mandateAuthorizationService;
    this.searchWatchService = searchWatchService;
    this.searchQueryService = searchQueryService;
    this.transaction = transaction;
    this.clock = clock;
  }

  /**
   * 끝난 검색의 조건으로 조건부 자동 결제를 건다. 패스키 확인은 controller가 먼저 한다.
   *
   * <p>회원 행을 잠가 같은 회원의 요청과 탈퇴를 한 줄로 세운다. 버튼을 두 번 눌러도 하나만 걸린다.
   *
   * <p>몇 주 뒤에야 알게 되지 않도록, 지금 알 수 있는 문제(결제 권한 · 카드 · 한도 · 인원 · 여권)는 걸 때 모두 거절한다.
   *
   * @throws GeneralException 이미 걸었으면 {@code AUTOPAY409_3}, 기한이 맞지 않으면 {@code AUTOPAY422_2} · {@code
   *     AUTOPAY422_3}, 지금 가격이 이미 목표가 이하면 {@code AUTOPAY422_1}. 그 밖에는 검색 · 결제 권한 · 카드 · 여행자 오류
   */
  public PriceWatchResDTO.PriceWatchInfo register(Long userId, PriceWatchReqDTO.Register request) {
    // 검색은 회원 행을 잠그기 전에 읽는다. selectedTrip은 트랜잭션 밖에서 돌아, 안에서 부르면 DB 연결을 두 개 잡는다.
    SearchWatchService.Trip trip =
        searchWatchService.trip(userId, request.searchId(), request.versionNo());
    SelectedTrip selected =
        searchQueryService.selectedTrip(userId, request.searchId(), request.versionNo());
    return Objects.requireNonNull(
        transaction.execute(tx -> register(userId, request, trip, selected)));
  }

  private PriceWatchResDTO.PriceWatchInfo register(
      Long userId,
      PriceWatchReqDTO.Register request,
      SearchWatchService.Trip trip,
      SelectedTrip selected) {
    userService.lockActiveUser(userId);
    if (store.watching(userId)) {
      throw new GeneralException(AutoPaymentErrorCode.ALREADY_WATCHING);
    }
    reservationService.requireReady(userId, Optional.empty());
    Instant now = clock.instant();

    if (!PriceWatchPolicy.deadlineAllowed(request.deadline(), trip.departureDate(), now)) {
      throw new GeneralException(AutoPaymentErrorCode.INVALID_DEADLINE);
    }
    PriceWatchSchedule chosen = request.chosenSchedule();
    if (chosen.atNight() && !request.agreedToNight()) {
      throw new GeneralException(AutoPaymentErrorCode.NIGHT_CONSENT_REQUIRED);
    }
    Instant deadlineAt = PriceWatchPolicy.endOf(request.deadline());
    requireMandateUntil(userId, deadlineAt);
    Money target = Money.krw(request.targetAmount());
    mandateAuthorizationService.authorize(
        userId, target, AutoPaymentReservationService.CATEGORIES, 0, now);
    if (trip.selectedAmount().amount() <= target.amount()) {
      throw new GeneralException(AutoPaymentErrorCode.TARGET_ALREADY_MET);
    }
    requireTravelers(userId, request, trip.adults(), selected);

    return PriceWatchResDTO.PriceWatchInfo.of(
        store.register(
            new PriceWatch(
                userId,
                new PriceWatch.Trip(
                    request.searchId(),
                    request.versionNo(),
                    trip.destination(),
                    trip.departureDate(),
                    trip.returnDate()),
                target,
                deadlineAt,
                request.travelerIds(),
                policy.spread(chosen, request.agreedToNight()),
                request.chosenWaitMinutes(),
                request.agreedToNight(),
                now)));
  }

  private void requireMandateUntil(Long userId, Instant deadlineAt) {
    try {
      mandateAuthorizationService.requireAutoAfterNotice(
          userId, AutoPaymentReservationService.CATEGORIES, deadlineAt.minusSeconds(1));
    } catch (GeneralException e) {
      // 지금은 쓸 수 있는 권한이라는 것을 앞에서 확인했다.
      throw new GeneralException(AutoPaymentErrorCode.DEADLINE_AFTER_MANDATE, e);
    }
  }

  private void requireTravelers(
      Long userId, PriceWatchReqDTO.Register request, int adults, SelectedTrip selected) {
    List<TravelerSnapshot> travelers = travelerService.snapshots(userId, request.travelerIds());
    if (travelers.size() != adults) {
      throw new GeneralException(CheckoutErrorCode.TRAVELER_COUNT_MISMATCH);
    }
    if (travelers.stream().anyMatch(traveler -> !traveler.hasPassport())) {
      throw new GeneralException(CheckoutErrorCode.PASSPORT_REQUIRED);
    }
    if (travelers.stream()
        .anyMatch(traveler ->
            CheckoutDraftService.passportExpiresBefore(
                traveler.passportExpiresOn(), selected.endsOn(), selected.domestic()))) {
      throw new GeneralException(CheckoutErrorCode.PASSPORT_EXPIRES_DURING_TRIP);
    }
  }

  public PriceWatchResDTO.PriceWatchList list(Long userId) {
    return new PriceWatchResDTO.PriceWatchList(
        clock.instant(),
        store.list(userId).stream().map(PriceWatchResDTO.PriceWatchInfo::of).toList());
  }

  /**
   * 멈춘다. 자동 결제로 넘긴 뒤면 자동 결제를 멈추고, 그러면 예약도 같은 트랜잭션에서 끝난다. 이미 끝났으면 바꾸지 않고 그대로 준다. 기능을 꺼도 멈출 수 있다.
   *
   * @throws GeneralException 내 것이 아니면 {@code AUTOPAY404_3}, 결제를 시작했으면 {@code AUTOPAY409_2}
   */
  public PriceWatchResDTO.PriceWatchInfo cancel(Long userId, Long priceWatchId) {
    PriceWatch watch = store.cancelByUser(userId, priceWatchId);
    // 멈추는 사이 이번 회차가 끝나 WATCHING으로 돌아가면 다시 멈춘다. 다음 회차는 몇 시간 뒤라 되풀이되지 않는다.
    for (int i = 0; i < MAX_CANCEL_TRIES && watch.getStatus() == PriceWatchStatus.BUYING; i++) {
      store
          .handedOver(watch)
          .ifPresent(payment -> autoPayments.cancelByUser(userId, payment.getId()));
      watch = store.cancelByUser(userId, priceWatchId);
    }
    return PriceWatchResDTO.PriceWatchInfo.of(watch);
  }
}
