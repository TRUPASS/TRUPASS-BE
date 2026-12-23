package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.checkout.dto.CheckoutReqDTO;
import com.trupass.core.domain.checkout.dto.CheckoutResDTO;
import com.trupass.core.domain.checkout.entity.CheckoutItem;
import com.trupass.core.domain.checkout.entity.CheckoutTraveler;
import com.trupass.core.domain.checkout.entity.CheckoutTrip;
import com.trupass.core.domain.checkout.exception.CheckoutErrorCode;
import com.trupass.core.domain.mandate.service.MandateAuthorizationService;
import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.dto.MerchantClientResDTO;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.payment.service.PaymentChargeService;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.service.SearchQueryService;
import com.trupass.core.domain.search.service.SelectedTrip;
import com.trupass.core.domain.traveler.entity.Traveler;
import com.trupass.core.domain.traveler.service.TravelerService;
import com.trupass.core.domain.traveler.service.TravelerSnapshot;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 주문 초안(승인 화면) 만들기. 검색에서 지금 고른 조합을 판매자별 항목으로 바꾸고, 판매자 견적으로 금액을 확정하고, 결제 권한으로 허락받은 뒤 사용자 승인을 기다리는
 * 초안(DRAFT)으로 저장한다.
 *
 * <p>순서: 조합 · 여행자 확인 → 결제 권한 미리 보기(검색 금액) → 판매자 견적(외부 호출, 트랜잭션 밖) → 결제 권한 허락(견적 금액) → 저장. 견적 금액이 검색
 * 금액과 달라도 초안을 만들고 {@code priceChanged}로 알린다. 사용자는 바뀐 금액을 보고 승인한다.
 *
 * <p>Mock 판매자 연동에서는 항공을 {@code trupass.checkout.flight-merchant-id}(기본 A), 숙소를 {@code
 * trupass.checkout.stay-merchant-id}(기본 B) 판매자에게 견적받는다.
 */
@Service
public class CheckoutDraftService {
  private static final Logger log = LoggerFactory.getLogger(CheckoutDraftService.class);
  private static final int TITLE_MAX = 200;
  private static final int ORDER_NAME_MAX = 100;

  /** 입국할 때 남아 있어야 안전한 여권 유효기간(개월). 나라마다 달라서 모자라도 막지 않고 알리기만 한다. */
  private static final int PASSPORT_SAFE_MONTHS = 6;

  private final SearchQueryService searchQueryService;
  private final TravelerService travelerService;
  private final MerchantClient merchantClient;
  private final MandateAuthorizationService mandateAuthorizationService;
  private final PaymentChargeService paymentChargeService;
  private final CheckoutStore store;
  private final Clock clock;
  private final String flightMerchantId;
  private final String stayMerchantId;
  private final Duration draftTtl;

  public CheckoutDraftService(
      SearchQueryService searchQueryService,
      TravelerService travelerService,
      MerchantClient merchantClient,
      MandateAuthorizationService mandateAuthorizationService,
      PaymentChargeService paymentChargeService,
      CheckoutStore store,
      Clock clock,
      @Value("${trupass.checkout.flight-merchant-id:A}") String flightMerchantId,
      @Value("${trupass.checkout.stay-merchant-id:B}") String stayMerchantId,
      @Value("${trupass.checkout.draft-ttl:10m}") Duration draftTtl) {
    this.searchQueryService = searchQueryService;
    this.travelerService = travelerService;
    this.merchantClient = merchantClient;
    this.mandateAuthorizationService = mandateAuthorizationService;
    this.paymentChargeService = paymentChargeService;
    this.store = store;
    this.clock = clock;
    this.flightMerchantId = flightMerchantId;
    this.stayMerchantId = stayMerchantId;
    this.draftTtl = draftTtl;
  }

  /** 판매자에게 물을 항목 하나. */
  private record Wanted(String merchantId, OfferCategory category, String title, long amount) {}

  /**
   * 초안을 만든다.
   *
   * @throws GeneralException 조합이 없으면 {@code COMBINATION404_1}(검색 결과 없음 · 남의 검색은 {@code
   *     SEARCH404_*}), 내 여행자가 아니면 {@code TRAVELER404_1}, 여행자 수가 검색 인원과 다르면 {@code CHECKOUT400_2},
   *     여권 없는 여행자가 있으면 {@code CHECKOUT400_3}, 해외 여행이 끝나기 전에 만료되는 여권이 있으면 {@code CHECKOUT400_4}, 결제
   *     권한 문제는 {@code MANDATE404_2} · {@code MANDATE422_*}, 판매자 오류는 {@code MERCHANT*}, 견적 통화가 다르면
   *     {@code CHECKOUT409_2}, 결제사가 결제 취소를 못 하면 {@code CHECKOUT503_1}
   */
  public CheckoutResDTO.CheckoutDraft create(Long userId, CheckoutReqDTO.CreateCheckout request) {
    if (!paymentChargeService.supportsCancel()) {
      throw new GeneralException(CheckoutErrorCode.PAYMENT_CANCEL_UNSUPPORTED);
    }
    SelectedTrip selected =
        searchQueryService.selectedTrip(userId, request.searchId(), request.versionNo());
    SearchResDTO.Combination combination = selected.combination();
    List<TravelerSnapshot> travelers = travelerService.snapshots(userId, request.travelerIds());
    if (travelers.size() != combination.flight().passengerCount()) {
      throw new GeneralException(CheckoutErrorCode.TRAVELER_COUNT_MISMATCH);
    }
    if (travelers.stream().anyMatch(t -> !t.hasPassport())) {
      throw new GeneralException(CheckoutErrorCode.PASSPORT_REQUIRED);
    }
    if (travelers.stream()
        .anyMatch(t -> passportExpiresBefore(t.passportExpiresOn(), selected.endsOn(), selected))) {
      throw new GeneralException(CheckoutErrorCode.PASSPORT_EXPIRES_DURING_TRIP);
    }

    String currency = combination.currency();
    List<Wanted> wanted =
        List.of(
            new Wanted(
                flightMerchantId,
                OfferCategory.FLIGHT,
                flightTitle(combination),
                combination.flightAmount()),
            new Wanted(
                stayMerchantId,
                OfferCategory.STAY,
                stayTitle(combination),
                combination.stayAmount()));
    Set<OfferCategory> categories = EnumSet.noneOf(OfferCategory.class);
    wanted.forEach(w -> categories.add(w.category()));

    // 판매자에게 묻기 전에, 검색 금액으로 결제 권한이 허락하는지 먼저 본다(쓸모없는 견적 호출을 줄인다).
    Instant now = clock.instant();
    long searched = wanted.stream().mapToLong(Wanted::amount).sum();
    mandateAuthorizationService.authorize(
        userId, new Money(searched, currency), categories, store.usedThisMonth(userId, now), now);

    String publicId = CheckoutService.newPublicId();
    List<CheckoutStore.DraftItem> items = new ArrayList<>();
    Instant expiresAt = now.plus(draftTtl);
    for (Wanted w : wanted) {
      MerchantClientResDTO.Quote quote =
          merchantClient.quote(
              new MerchantClientReqDTO.Quote(
                  w.merchantId(),
                  w.title(),
                  new Money(w.amount(), currency),
                  IdempotencyKey.of(publicId, w.merchantId(), "QUOTE")));
      if (!quote.amount().currency().equals(currency)) {
        throw new GeneralException(CheckoutErrorCode.AMOUNT_MISMATCH);
      }
      items.add(
          new CheckoutStore.DraftItem(
              w.merchantId(),
              quote.offerId(),
              w.category(),
              w.title(),
              quote.amount().amount(),
              w.amount()));
      if (quote.expiresAt() != null && quote.expiresAt().isBefore(expiresAt)) {
        expiresAt = quote.expiresAt();
      }
    }

    now = clock.instant();
    long total = items.stream().mapToLong(CheckoutStore.DraftItem::amount).sum();
    MandateAuthorizationService.Grant grant =
        mandateAuthorizationService.authorize(
            userId, new Money(total, currency), categories, store.usedThisMonth(userId, now), now);
    paymentChargeService.requireUsable(userId, grant.paymentMethodId());

    CheckoutStore.Snapshot created =
        store.createDraft(
            new CheckoutStore.NewDraft(
                userId,
                grant.paymentMethodId(),
                grant.mandateId(),
                request.searchId(),
                request.versionNo(),
                orderName(combination),
                currency,
                expiresAt,
                items,
                travelers,
                checkoutId -> trip(checkoutId, selected, grant)),
            publicId,
            now);
    log.info(
        "checkout draft created: checkout={} total={} priceChanged={}",
        created.checkout().getId(),
        total,
        total != searched);
    return draft(created, store.travelers(created.checkout().getId()), selected, grant);
  }

  /** 여권이 그날 전에 만료되는지(만료일 당일까지 유효하다). 국내 여행은 여권을 쓰지 않아 보지 않는다. */
  private static boolean passportExpiresBefore(
      @Nullable LocalDate expiresOn, LocalDate day, SelectedTrip selected) {
    return !selected.domestic() && expiresOn != null && expiresOn.isBefore(day);
  }

  /** 내 여행에 보일 복사본. 견적을 받은 바로 그 조합이다. */
  private static CheckoutTrip trip(
      Long checkoutId, SelectedTrip selected, MandateAuthorizationService.Grant grant) {
    SearchResDTO.CombinationFlight flight = selected.combination().flight();
    SearchResDTO.CombinationStay stay = selected.combination().stay();
    return new CheckoutTrip(
        checkoutId,
        selected.searchVersionId(),
        stay.stayOfferId(),
        selected.destinationCityCode(),
        selected.destinationName(),
        stay.nights(),
        flight.passengerCount(),
        flight.airlineName(),
        flight.cabinClass(),
        leg(selected.outbound()),
        selected.inbound() == null ? null : leg(selected.inbound()),
        new CheckoutTrip.Stay(
            stay.hotelName(),
            stay.roomType(),
            stay.address(),
            stay.latitude(),
            stay.longitude(),
            stay.breakfastIncluded(),
            selected.checkIn(),
            selected.checkOut()),
        grant.cardCompany(),
        grant.cardLast4());
  }

  private static CheckoutTrip.Leg leg(SearchResDTO.FlightLeg leg) {
    return new CheckoutTrip.Leg(
        leg.flightNo(),
        leg.origin(),
        leg.destination(),
        leg.departingAt(),
        leg.arrivingAt(),
        leg.durationMinutes(),
        leg.stops());
  }

  static CheckoutResDTO.CheckoutDraft draft(
      CheckoutStore.Snapshot snapshot,
      List<CheckoutTraveler> travelers,
      SelectedTrip selected,
      MandateAuthorizationService.Grant grant) {
    var checkout = snapshot.checkout();
    LocalDate passportSafeUntil =
        selected.outbound().arrivingAt().toLocalDate().plusMonths(PASSPORT_SAFE_MONTHS);
    List<CheckoutResDTO.CheckoutDraftItem> items =
        snapshot.items().stream().map(CheckoutDraftService::draftItem).toList();
    return new CheckoutResDTO.CheckoutDraft(
        checkout.getId(),
        checkout.getStatus().name(),
        checkout.getOrderName(),
        items,
        checkout.getTotalAmount(),
        checkout.getCurrency(),
        items.stream().anyMatch(i -> i.amount() != i.searchedAmount()),
        grant.passkeyRequired(),
        checkout.getExpiresAt(),
        new CheckoutResDTO.CheckoutCard(grant.cardCompany(), grant.cardLast4()),
        travelers.stream()
            .map(t ->
                new CheckoutResDTO.CheckoutDraftTraveler(
                    t.getTravelerId(),
                    t.getNameKo(),
                    t.getFamilyName(),
                    t.getGivenName(),
                    t.getPassportNumber() == null ? null : Traveler.mask(t.getPassportNumber()),
                    passportExpiresBefore(t.getPassportExpiresOn(), passportSafeUntil, selected)))
            .toList());
  }

  private static CheckoutResDTO.CheckoutDraftItem draftItem(CheckoutItem item) {
    return new CheckoutResDTO.CheckoutDraftItem(
        item.getMerchantId(),
        item.getCategory(),
        item.getTitle(),
        item.getAmount(),
        item.getSearchedAmount() == null ? item.getAmount() : item.getSearchedAmount());
  }

  /** 예: "대한항공 KE723 · KE724 (2명)". */
  static String flightTitle(SearchResDTO.Combination c) {
    SearchResDTO.CombinationFlight f = c.flight();
    StringBuilder title =
        new StringBuilder(f.airlineName()).append(' ').append(f.outboundFlightNo());
    if (f.inboundFlightNo() != null && !f.inboundFlightNo().isBlank()) {
      title.append(" · ").append(f.inboundFlightNo());
    }
    title.append(" (").append(f.passengerCount()).append("명)");
    return cut(title.toString(), TITLE_MAX);
  }

  /** 예: "도쿄 신주쿠 호텔 2박 · 스탠더드 더블". */
  static String stayTitle(SearchResDTO.Combination c) {
    SearchResDTO.CombinationStay s = c.stay();
    String title = s.hotelName() + " " + s.nights() + "박";
    if (s.roomType() != null && !s.roomType().isBlank()) {
      title += " · " + s.roomType();
    }
    return cut(title, TITLE_MAX);
  }

  /** PG 결제 이름. 예: "대한항공 항공권 · 도쿄 신주쿠 호텔 2박". */
  static String orderName(SearchResDTO.Combination c) {
    return cut(
        c.flight().airlineName() + " 항공권 · " + c.stay().hotelName() + " " + c.stay().nights() + "박",
        ORDER_NAME_MAX);
  }

  private static String cut(String value, int max) {
    return value.length() <= max ? value : value.substring(0, max);
  }
}
