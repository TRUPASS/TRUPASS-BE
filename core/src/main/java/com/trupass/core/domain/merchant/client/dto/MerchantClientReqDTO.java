package com.trupass.core.domain.merchant.client.dto;

import com.trupass.core.domain.merchant.entity.enums.OfferCategory;
import com.trupass.core.domain.traveler.entity.enums.TravelerGender;
import com.trupass.core.global.common.IdempotencyKey;
import com.trupass.core.global.common.Money;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** {@code MerchantClient}에 넘기는 요청 형식. */
public final class MerchantClientReqDTO {
  private MerchantClientReqDTO() {}

  /** 상품 검색 조건. 카테고리가 비어 있으면 전체를 찾는다. */
  public record SearchOffers(
      String destination,
      LocalDate startDate,
      LocalDate endDate,
      int travelers,
      Set<OfferCategory> categories) {
    public SearchOffers {
      categories =
          categories == null || categories.isEmpty()
              ? Set.copyOf(EnumSet.allOf(OfferCategory.class))
              : Set.copyOf(categories);
    }
  }

  /**
   * 검색에서 고른 상품.
   *
   * @param source 검색 공급사(예: {@code DUFFEL_TEST}, {@code LITEAPI_SANDBOX}). 예약까지 되는 곳인지 판매자 구현체가 본다.
   * @param offerId 그 공급사의 상품 번호.
   */
  public record SearchedOffer(String source, String offerId) {}

  /**
   * 예약에 적을 여행자. 여권번호가 들어 있어 기록에 남기지 않는다({@code toString}에서 뺀다).
   *
   * @param familyName 여권의 로마자 성
   * @param givenName 여권의 로마자 이름
   */
  public record Traveler(
      String familyName,
      String givenName,
      LocalDate birthDate,
      TravelerGender gender,
      @Nullable String passportNumber,
      @Nullable LocalDate passportExpiresOn,
      @Nullable String passportIssuingCountry) {
    @Override
    public String toString() {
      return "Traveler[redacted]";
    }
  }

  /**
   * 견적 요청.
   *
   * @param offer 검색에서 고른 상품. 실제 공급사는 이 번호로 지금 값을 다시 묻는다.
   * @param title 상품 이름(판매자 화면 · 영수증에 쓴다).
   * @param amount 검색에서 본 금액(전체 인원 · 전체 기간).
   */
  public record Quote(
      String merchantId,
      SearchedOffer offer,
      String title,
      Money amount,
      IdempotencyKey idempotencyKey) {}

  /**
   * 자리 잡기(HOLD). {@code travelers}는 예약자 이름이 있어야 자리를 잡는 공급사가 쓴다.
   *
   * @param again 같은 요청을 앞서 보냈을 수 있다(결과를 모른다). 멱등키를 받지 않는 공급사는 새로 만들지 않고 만들어진 것을 찾기만 한다.
   */
  public record Hold(
      String merchantId,
      String offerId,
      int quantity,
      List<Traveler> travelers,
      IdempotencyKey idempotencyKey,
      boolean again) {}

  /**
   * Trupass → 판매자 대금 지급(PAY). 자리를 따로 잡아 주지 않는 공급사는 이때 여행자 이름으로 예약을 만든다.
   *
   * @param again {@link Hold#again}과 같다. 두 번 결제하지 않게 한다.
   */
  public record Pay(
      String merchantId,
      String holdId,
      Money amount,
      List<Traveler> travelers,
      IdempotencyKey idempotencyKey,
      boolean again) {}
}
