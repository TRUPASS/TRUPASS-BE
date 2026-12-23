package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.dto.PaymentHistoryResDTO;
import com.trupass.core.domain.checkout.dto.PaymentHistoryResDTO.PaymentStatus;
import com.trupass.core.domain.checkout.entity.Checkout;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStatus;
import com.trupass.core.domain.checkout.entity.enums.CheckoutStepType;
import com.trupass.core.domain.checkout.repository.CheckoutRepository;
import com.trupass.core.domain.checkout.repository.CheckoutTripRepository;
import com.trupass.core.domain.ledger.service.LedgerService;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 결제 내역. 금액과 시각은 원장에서 읽는다. */
@Service
@Transactional(readOnly = true)
public class PaymentHistoryService {
  private final CheckoutRepository checkoutRepository;
  private final CheckoutTripRepository tripRepository;
  private final LedgerService ledgerService;

  public PaymentHistoryService(
      CheckoutRepository checkoutRepository,
      CheckoutTripRepository tripRepository,
      LedgerService ledgerService) {
    this.checkoutRepository = checkoutRepository;
    this.tripRepository = tripRepository;
    this.ledgerService = ledgerService;
  }

  /**
   * 내가 결제한 주문을 최근 순으로 준다. 결제됐는지 몰라 확인 중인 주문도 넣는다.
   *
   * @param before 이 주문보다 앞선 것만. 첫 쪽이면 null
   */
  public PaymentHistoryResDTO.PaymentPage list(Long userId, @Nullable Long before, int size) {
    // 하나 더 읽어 다음 쪽이 있는지 본다.
    List<Checkout> found =
        checkoutRepository.findPaid(
            userId,
            before == null ? Long.MAX_VALUE : before,
            CheckoutStepType.COLLECT,
            CheckoutStatus.NEEDS_MANUAL_REVIEW,
            Limit.of(size + 1));
    List<Checkout> page = found.subList(0, Math.min(size, found.size()));
    List<Long> ids = page.stream().map(Checkout::getId).toList();
    Map<Long, LedgerService.CustomerTotals> totals = ledgerService.customerTotals(ids);
    Map<Long, CheckoutTrip> trips =
        tripRepository.findAllById(ids).stream()
            .collect(Collectors.toMap(CheckoutTrip::getCheckoutId, Function.identity()));
    return new PaymentHistoryResDTO.PaymentPage(
        page.stream().map(c -> row(c, totals.get(c.getId()), trips.get(c.getId()))).toList(),
        found.size() > size ? page.getLast().getId() : null);
  }

  private static PaymentHistoryResDTO.PaymentRow row(
      Checkout checkout,
      LedgerService.@Nullable CustomerTotals totals,
      @Nullable CheckoutTrip trip) {
    long paid = totals == null || totals.paid() == 0 ? checkout.getTotalAmount() : totals.paid();
    long refunded = totals == null ? 0 : totals.refunded();
    return new PaymentHistoryResDTO.PaymentRow(
        checkout.getId(),
        checkout.orderNo(),
        checkout.getOrderName(),
        status(checkout.getStatus(), paid, refunded),
        paid,
        refunded,
        checkout.getCurrency(),
        trip == null ? null : trip.getCardCompany(),
        trip == null ? null : trip.getCardLast4(),
        totals == null ? null : totals.paidAt(),
        totals == null ? null : totals.refundedAt(),
        trip != null && CheckoutTripService.isBooked(checkout) ? checkout.getId() : null);
  }

  private static PaymentStatus status(CheckoutStatus status, long paid, long refunded) {
    return switch (status) {
      case DRAFT, IN_PROGRESS -> PaymentStatus.PROCESSING;
      case COMPLETED -> PaymentStatus.PAID;
      case COMPENSATING, CANCELLING -> PaymentStatus.REFUNDING;
      case COMPENSATED, CANCELLED ->
          refunded >= paid ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED;
      case NEEDS_MANUAL_REVIEW -> PaymentStatus.UNDER_REVIEW;
    };
  }
}
