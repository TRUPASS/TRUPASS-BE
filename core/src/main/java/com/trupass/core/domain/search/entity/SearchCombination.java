package com.trupass.core.domain.search.entity;

import com.trupass.core.global.common.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 사용자가 고른 조합. 버전마다 하나이고, 검색이 끝나면 1순위 추천 조합으로 만들어 둔다.
 *
 * <p>금액은 클라이언트가 보낸 값이 아니라 저장된 후보의 원화 금액으로 다시 계산한 값이다. 추가 선택(addon)은 아직 없어서 addonAmount는 0이다.
 */
@Entity
@Table(name = "search_combinations")
public class SearchCombination {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "search_version_id", nullable = false)
  private Long searchVersionId;

  @Column(name = "flight_offer_id", nullable = false)
  private Long flightOfferId;

  @Column(name = "stay_offer_id", nullable = false)
  private Long stayOfferId;

  @Column(name = "flight_amount", nullable = false)
  private long flightAmount;

  @Column(name = "stay_amount", nullable = false)
  private long stayAmount;

  @Column(name = "addon_amount", nullable = false)
  private long addonAmount;

  @Column(name = "total_amount", nullable = false)
  private long totalAmount;

  @Column(nullable = false, length = 3)
  private String currency;

  @Column(name = "selected_at", nullable = false)
  private Instant selectedAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected SearchCombination() {}

  public SearchCombination(
      Long searchVersionId,
      SearchFlightOffer flight,
      SearchStayOffer stay,
      Money addons,
      Instant now) {
    this.searchVersionId = searchVersionId;
    this.selectedAt = now;
    apply(flight, stay, addons, now);
  }

  /** 다른 항공·숙소로 바꾼다. 금액을 후보 금액으로 다시 계산한다. */
  public void change(SearchFlightOffer flight, SearchStayOffer stay, Money addons, Instant now) {
    apply(flight, stay, addons, now);
  }

  private void apply(SearchFlightOffer flight, SearchStayOffer stay, Money addons, Instant now) {
    Money flightKrw = Money.krw(flight.getPriceKrw());
    Money stayKrw = Money.krw(stay.getPriceKrw());
    Money total = flightKrw.plus(stayKrw).plus(addons);
    this.flightOfferId = flight.getId();
    this.stayOfferId = stay.getId();
    this.flightAmount = flightKrw.amount();
    this.stayAmount = stayKrw.amount();
    this.addonAmount = addons.amount();
    this.totalAmount = total.amount();
    this.currency = total.currency();
    this.updatedAt = now;
  }

  public Long getId() {
    return id;
  }

  public Long getSearchVersionId() {
    return searchVersionId;
  }

  public Long getFlightOfferId() {
    return flightOfferId;
  }

  public Long getStayOfferId() {
    return stayOfferId;
  }

  public long getFlightAmount() {
    return flightAmount;
  }

  public long getStayAmount() {
    return stayAmount;
  }

  public long getAddonAmount() {
    return addonAmount;
  }

  public long getTotalAmount() {
    return totalAmount;
  }

  public String getCurrency() {
    return currency;
  }

  public Instant getSelectedAt() {
    return selectedAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
