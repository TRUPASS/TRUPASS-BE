package com.trupass.core.domain.autopayment.service;

import com.trupass.core.domain.autopayment.entity.AutoPayment;
import com.trupass.core.domain.autopayment.exception.AutoPaymentErrorCode;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.mandate.service.MandateAuthorizationService;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.domain.search.service.SearchAutoPayment;
import com.trupass.core.domain.traveler.service.TravelerService;
import com.trupass.core.domain.user.service.UserService;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 검색을 시작하며 자동 결제를 켠다. 켤 수 없으면 까닭을 던져 검색도 시작하지 않게 한다. */
@Service
public class AutoPaymentReservationService implements SearchAutoPayment {

  /** 주문에 늘 들어가는 항목. 결제 권한이 모두 허락해야 한다. */
  static final Set<OfferCategory> CATEGORIES = EnumSet.of(OfferCategory.FLIGHT, OfferCategory.STAY);

  private final AutoPaymentPolicy policy;
  private final AutoPaymentStore store;
  private final UserService userService;
  private final TravelerService travelerService;
  private final MandateAuthorizationService mandateAuthorizationService;
  private final PaymentChargeService paymentChargeService;
  private final Clock clock;

  AutoPaymentReservationService(
      AutoPaymentPolicy policy,
      AutoPaymentStore store,
      UserService userService,
      TravelerService travelerService,
      MandateAuthorizationService mandateAuthorizationService,
      PaymentChargeService paymentChargeService,
      Clock clock) {
    this.policy = policy;
    this.store = store;
    this.userService = userService;
    this.travelerService = travelerService;
    this.mandateAuthorizationService = mandateAuthorizationService;
    this.paymentChargeService = paymentChargeService;
    this.clock = clock;
  }

  /**
   * {@inheritDoc}
   *
   * <p>회원 행을 잠가 같은 회원의 요청과 탈퇴를 한 줄로 세운다.
   *
   * @throws GeneralException {@link #requireReady}가 던지는 것과, 내 여행자가 아니면 {@code TRAVELER404_1}, 여권
   *     정보가 없는 여행자가 있으면 {@code CHECKOUT400_3}
   */
  @Override
  public void requireAvailable(Long userId, SearchReqDTO.AutoPayment request) {
    requireAvailable(userId, request.travelerIds());
  }

  /**
   * 이 조건으로 켤 수 있는지 본다. 회원 행을 잠가 같은 회원의 요청과 탈퇴를 한 줄로 세운다. 부르는 쪽 트랜잭션 안에서 쓴다.
   *
   * @throws GeneralException {@link #requireReady}가 던지는 것과, 최대 금액이 결제 권한의 한도를 넘으면 {@code
   *     MANDATE422_2} · {@code MANDATE422_3}, 내 여행자가 아니면 {@code TRAVELER404_1}, 여권 정보가 없는 여행자가 있으면
   *     {@code CHECKOUT400_3}
   */
  void requireAvailable(Long userId, AutoPaymentTerms terms) {
    requireAvailable(userId, terms.travelerIds());
    mandateAuthorizationService.authorize(
        userId, new Money(terms.maxAmount(), terms.currency()), CATEGORIES, 0, clock.instant());
  }

  private void requireAvailable(Long userId, List<Long> travelerIds) {
    userService.lockActiveUser(userId);
    requireReady(userId, store.active(userId));
    if (travelerService.snapshots(userId, travelerIds).stream()
        .anyMatch(traveler -> !traveler.hasPassport())) {
      throw new GeneralException(CheckoutErrorCode.PASSPORT_REQUIRED);
    }
  }

  @Override
  public Long reserve(Long userId, Long searchId, int versionNo, SearchReqDTO.AutoPayment request) {
    return store.reserve(userId, searchId, versionNo, request.travelerIds()).getId();
  }

  @Override
  public boolean reserved(Long searchId, int versionNo) {
    return store.find(searchId, versionNo).isPresent();
  }

  /**
   * 여행자를 고르기 전에 알 수 있는 조건을 본다.
   *
   * @param pending 그 회원이 기다리는 자동 결제
   * @throws GeneralException 열지 않았으면 {@code AUTOPAY503_1}, 이미 기다리는 것이 있으면 {@code AUTOPAY409_1}, 결제
   *     권한 문제는 {@code MANDATE404_2} · {@code MANDATE409_2} · {@code MANDATE422_1}, 카드를 쓸 수 없으면
   *     {@code PAYMENT404_2}, 결제사가 결제 취소를 못 하면 {@code CHECKOUT503_1}
   */
  void requireReady(Long userId, Optional<AutoPayment> pending) {
    if (!policy.openFor(userId)) {
      throw new GeneralException(AutoPaymentErrorCode.UNAVAILABLE);
    }
    if (pending.isPresent()) {
      throw new GeneralException(AutoPaymentErrorCode.ALREADY_WAITING);
    }
    MandateAuthorizationService.Grant grant =
        mandateAuthorizationService.requireAutoAfterNotice(userId, CATEGORIES, clock.instant());
    paymentChargeService.requireUsable(userId, grant.paymentMethodId());
    if (!paymentChargeService.supportsCancel()) {
      throw new GeneralException(CheckoutErrorCode.PAYMENT_CANCEL_UNSUPPORTED);
    }
  }
}
