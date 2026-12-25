package com.trupass.core.domain.checkout.service;

import com.trupass.core.domain.merchant.client.MerchantClient;
import com.trupass.core.domain.merchant.client.dto.MerchantClientReqDTO;
import com.trupass.core.domain.merchant.client.dto.MerchantClientResDTO;
import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.merchant.exception.MerchantErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 테스트용 판매자. mock-merchant처럼 멱등키별로 첫 응답(성공 · 4xx 거절)을 저장해 같은 키에 그대로 돌려주고, 5xx · 시간 초과는 저장하지 않는다.
 *
 * <p>{@link #fail}로 다음 호출의 실패를 심는다. {@link Fault#AFTER}는 판매자가 처리한 뒤 응답만 잃은 시간 초과(결과를 모르는 실패)다.
 */
public final class FakeMerchant implements MerchantClient {

  public enum Op {
    QUOTE,
    HOLD,
    PAY,
    CONFIRM,
    CANCEL_QUOTE,
    CANCEL,
    RELEASE
  }

  public enum Fault {
    /** 처리하지 않고 이 코드로 실패한다. 4xx 코드면 멱등키에 저장한다. */
    BEFORE,
    /** 처리한 뒤 응답을 잃는다(TIMEOUT). 같은 키로 다시 부르면 처리한 결과를 돌려준다. */
    AFTER
  }

  private record Planned(Fault fault, MerchantErrorCode code) {}

  private record HoldState(
      String holdId, String merchantId, String offerId, long amount, String status) {
    HoldState with(String newStatus) {
      return new HoldState(holdId, merchantId, offerId, amount, newStatus);
    }
  }

  private static final Instant QUOTE_EXPIRES_AT = Instant.parse("2026-12-01T00:15:00Z");

  private final Map<String, Long> prices = new ConcurrentHashMap<>();
  private final Map<String, Deque<Planned>> plans = new ConcurrentHashMap<>();
  private final Map<String, Object> replies = new ConcurrentHashMap<>();
  private final Map<String, HoldState> holds = new ConcurrentHashMap<>();
  private final Map<String, String> bookingHolds = new ConcurrentHashMap<>();
  private final List<String> calls = Collections.synchronizedList(new ArrayList<>());
  private final Map<String, Runnable> hooks = new ConcurrentHashMap<>();
  private final Map<String, Long> quotePrices = new ConcurrentHashMap<>();
  private volatile Instant quoteExpiresAt = QUOTE_EXPIRES_AT;
  private final Map<String, Long> refundFees = new ConcurrentHashMap<>();
  private final Map<String, String> references = new ConcurrentHashMap<>();
  private final Map<String, MerchantClientReqDTO.SearchedOffer> searchedOffers =
      new ConcurrentHashMap<>();
  private final List<String> repeats = Collections.synchronizedList(new ArrayList<>());
  private volatile List<MerchantClientReqDTO.Traveler> travelers = List.of();
  private final Map<String, OfferCategory> categories =
      new ConcurrentHashMap<>(Map.of("A", OfferCategory.FLIGHT, "B", OfferCategory.STAY));

  public void reset() {
    prices.clear();
    plans.clear();
    replies.clear();
    holds.clear();
    bookingHolds.clear();
    calls.clear();
    hooks.clear();
    quotePrices.clear();
    quoteExpiresAt = QUOTE_EXPIRES_AT;
    refundFees.clear();
    references.clear();
    searchedOffers.clear();
    repeats.clear();
    travelers = List.of();
  }

  /** 다음 견적부터 이 시각에 만료되게 한다. */
  public void quoteExpiresAt(Instant expiresAt) {
    quoteExpiresAt = expiresAt;
  }

  /** 판매자 {@code merchantId}가 확정할 때 여행자가 쓰는 예약번호를 따로 주게 한다. */
  public void reference(String merchantId, String reference) {
    references.put(merchantId, reference);
  }

  /** 견적 때 받은, 검색에서 고른 상품. */
  public MerchantClientReqDTO.SearchedOffer searchedOffer(String merchantId) {
    return searchedOffers.get(merchantId);
  }

  /** HOLD · PAY에서 마지막으로 받은 여행자. */
  public List<MerchantClientReqDTO.Traveler> travelers() {
    return travelers;
  }

  /** "앞서 불렀을 수 있다"고 알려 온 HOLD · PAY 호출("PAY A"처럼). */
  public List<String> repeats() {
    synchronized (repeats) {
      return List.copyOf(repeats);
    }
  }

  private void received(
      Op op, String merchantId, List<MerchantClientReqDTO.Traveler> received, boolean again) {
    travelers = received;
    if (again) {
      repeats.add(op + " " + merchantId);
    }
  }

  @Override
  public String merchantFor(OfferCategory category) {
    return category == OfferCategory.FLIGHT ? "A" : "B";
  }

  /** 판매자가 예약을 취소할 때 {@code fee}를 떼고 돌려주게 한다. */
  public void refundFee(String merchantId, long fee) {
    refundFees.put(merchantId, fee);
  }

  /** 판매자 {@code merchantId}가 견적에서 요청 금액 대신 {@code amount}를 부르게 한다(그사이 값이 바뀌었다). */
  public void quotePrice(String merchantId, long amount) {
    quotePrices.put(merchantId, amount);
  }

  public void offer(String offerId, long amount) {
    prices.put(offerId, amount);
  }

  /** 판매자 {@code merchantId}의 다음 {@code op} 호출을 {@code times}번 실패시킨다. */
  public void fail(Op op, String merchantId, Fault fault, MerchantErrorCode code, int times) {
    Deque<Planned> queue =
        plans.computeIfAbsent(op + " " + merchantId, ignored -> new ArrayDeque<>());
    for (int i = 0; i < times; i++) {
      queue.add(new Planned(fault, code));
    }
  }

  /**
   * 판매자 {@code merchantId}의 다음 {@code op} 호출 한 번에서, 처리하기 전에 {@code hook}을 부른다. hook이 던지면 그 호출이 그
   * 예외로 실패한다. 호출이 오래 걸리는 사이 다른 일이 벌어지는 상황(예: lease가 끝나 다른 실행자가 넘겨받는다)을 만든다.
   */
  public void beforeNext(Op op, String merchantId, Runnable hook) {
    hooks.put(op + " " + merchantId, hook);
  }

  /** 호출 기록("HOLD A"처럼). 같은 키로 다시 부른 호출도 남는다. */
  public List<String> calls() {
    synchronized (calls) {
      return List.copyOf(calls);
    }
  }

  /** 판매자 쪽에 실제로 만들어진 hold 수. */
  public long holdCount(String merchantId) {
    return holds.values().stream().filter(h -> h.merchantId().equals(merchantId)).count();
  }

  public String holdStatus(String merchantId) {
    return holds.values().stream()
        .filter(h -> h.merchantId().equals(merchantId))
        .map(HoldState::status)
        .findFirst()
        .orElse(null);
  }

  @Override
  public List<MerchantClientResDTO.Offer> searchOffers(MerchantClientReqDTO.SearchOffers request) {
    return List.of();
  }

  /**
   * 견적. 요청 금액으로 {@code Q-<merchant>-<n>} 상품을 만든다. {@link #quotePrice}로 판매자가 다른 금액을 부르게 할 수 있다. 같은
   * 멱등키면 처음 견적을 돌려준다.
   */
  @Override
  public MerchantClientResDTO.Quote quote(MerchantClientReqDTO.Quote request) {
    searchedOffers.put(request.merchantId(), request.offer());
    return handle(
        Op.QUOTE,
        request.merchantId(),
        request.idempotencyKey(),
        () -> {
          long amount = quotePrices.getOrDefault(request.merchantId(), request.amount().amount());
          String offerId = "Q-" + request.merchantId() + "-" + prices.size();
          prices.put(offerId, amount);
          return new MerchantClientResDTO.Quote(
              offerId,
              request.merchantId(),
              categories.getOrDefault(request.merchantId(), OfferCategory.FLIGHT),
              request.title(),
              new Money(amount, request.amount().currency()),
              quoteExpiresAt);
        });
  }

  @Override
  public MerchantClientResDTO.Hold hold(MerchantClientReqDTO.Hold request) {
    received(Op.HOLD, request.merchantId(), request.travelers(), request.again());
    return handle(
        Op.HOLD,
        request.merchantId(),
        request.idempotencyKey(),
        () -> {
          Long price = prices.get(request.offerId());
          if (price == null) {
            throw new GeneralException(MerchantErrorCode.OFFER_NOT_FOUND);
          }
          String holdId = "h_" + request.merchantId() + "_" + holds.size();
          holds.put(
              holdId,
              new HoldState(holdId, request.merchantId(), request.offerId(), price, "HELD"));
          return new MerchantClientResDTO.Hold(
              holdId,
              request.merchantId(),
              request.offerId(),
              Money.krw(price),
              Instant.parse("2026-12-01T00:10:00Z"));
        });
  }

  @Override
  public void release(String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    handle(
        Op.RELEASE,
        merchantId,
        idempotencyKey,
        () -> {
          HoldState hold = requireHold(holdId);
          if (!hold.status().equals("HELD") && !hold.status().equals("RELEASED")) {
            throw new GeneralException(MerchantErrorCode.REJECTED);
          }
          holds.put(holdId, hold.with("RELEASED"));
          return holdId;
        });
  }

  @Override
  public MerchantClientResDTO.Payment pay(MerchantClientReqDTO.Pay request) {
    received(Op.PAY, request.merchantId(), request.travelers(), request.again());
    return handle(
        Op.PAY,
        request.merchantId(),
        request.idempotencyKey(),
        () -> {
          HoldState hold = requireHold(request.holdId());
          if (!hold.status().equals("HELD")) {
            throw new GeneralException(MerchantErrorCode.REJECTED);
          }
          holds.put(hold.holdId(), hold.with("PAID"));
          return new MerchantClientResDTO.Payment(hold.holdId(), request.amount(), Instant.now());
        });
  }

  @Override
  public MerchantClientResDTO.Booking confirm(
      String merchantId, String holdId, IdempotencyKey idempotencyKey) {
    return handle(
        Op.CONFIRM,
        merchantId,
        idempotencyKey,
        () -> {
          HoldState hold = requireHold(holdId);
          if (!hold.status().equals("PAID")) {
            throw new GeneralException(MerchantErrorCode.REJECTED);
          }
          holds.put(holdId, hold.with("CONFIRMED"));
          String bookingId = "b_" + holdId;
          bookingHolds.put(bookingId, holdId);
          return new MerchantClientResDTO.Booking(
              bookingId, references.get(merchantId), holdId, merchantId, Instant.now());
        });
  }

  /** 취소 견적. 부작용이 없어 멱등키가 없고, 심은 실패만 한 번씩 던진다. */
  @Override
  public MerchantClientResDTO.CancellationQuote quoteCancellation(
      String merchantId, String bookingId) {
    calls.add(Op.CANCEL_QUOTE + " " + merchantId);
    Deque<Planned> queue = plans.get(Op.CANCEL_QUOTE + " " + merchantId);
    Planned planned = queue == null ? null : queue.poll();
    if (planned != null) {
      throw new GeneralException(planned.code());
    }
    String holdId = bookingHolds.get(bookingId);
    if (holdId == null) {
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    HoldState hold = requireHold(holdId);
    return new MerchantClientResDTO.CancellationQuote(
        bookingId, Money.krw(hold.amount() - refundFees.getOrDefault(merchantId, 0L)));
  }

  @Override
  public MerchantClientResDTO.Cancellation cancel(
      String merchantId, String bookingId, IdempotencyKey idempotencyKey) {
    return handle(
        Op.CANCEL,
        merchantId,
        idempotencyKey,
        () -> {
          String holdId = bookingHolds.get(bookingId);
          if (holdId == null) {
            throw new GeneralException(MerchantErrorCode.REJECTED);
          }
          HoldState hold = requireHold(holdId);
          holds.put(holdId, hold.with("CANCELLED"));
          return new MerchantClientResDTO.Cancellation(
              bookingId,
              Money.krw(hold.amount() - refundFees.getOrDefault(hold.merchantId(), 0L)),
              Instant.now());
        });
  }

  private HoldState requireHold(String holdId) {
    HoldState hold = holdId == null ? null : holds.get(holdId);
    if (hold == null) {
      throw new GeneralException(MerchantErrorCode.REJECTED);
    }
    return hold;
  }

  @SuppressWarnings("unchecked")
  private synchronized <T> T handle(
      Op op, String merchantId, IdempotencyKey key, Supplier<T> action) {
    calls.add(op + " " + merchantId);
    Runnable hook = hooks.remove(op + " " + merchantId);
    if (hook != null) {
      hook.run();
    }
    Deque<Planned> queue = plans.get(op + " " + merchantId);
    Planned planned = queue == null ? null : queue.poll();
    Object stored = replies.get(key.value());
    if (planned != null && planned.fault() == Fault.BEFORE) {
      if (stored == null && isClientError(planned.code())) {
        replies.put(key.value(), new GeneralException(planned.code()));
      }
      throw new GeneralException(planned.code());
    }
    if (stored == null) {
      try {
        stored = action.get();
      } catch (GeneralException e) {
        stored = e;
      }
      replies.put(key.value(), stored);
    }
    if (planned != null) {
      // 처리(또는 저장된 응답 재생)는 했지만 응답을 잃었다.
      throw new GeneralException(MerchantErrorCode.TIMEOUT);
    }
    if (stored instanceof GeneralException e) {
      throw new GeneralException((MerchantErrorCode) e.getErrorCode());
    }
    return (T) stored;
  }

  private static boolean isClientError(MerchantErrorCode code) {
    return code != MerchantErrorCode.TIMEOUT && code != MerchantErrorCode.UNAVAILABLE;
  }
}
