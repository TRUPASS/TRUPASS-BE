package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchResDTO;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * 검색 버전에서 지금 고른 여행. 주문이 견적을 받고 여행을 복사해 두는 데 쓴다. 조합과 항공 · 숙소 일정을 한 번에 읽은 값이라, 그사이 사용자가 조합을 바꿔도 서로
 * 어긋나지 않는다.
 *
 * @param destinationCityCode 도착 도시 코드. 조건에 없으면 null
 * @param destinationName 도착 도시 이름(예: "도쿄"). 모르는 도시면 사용자가 쓴 말, 그것도 없으면 null
 * @param domestic 출발 도시와 도착 도시가 같은 나라인지. 모르는 도시가 섞이면 false(해외로 본다)
 * @param inbound 오는 편. 편도면 null
 */
public record SelectedTrip(
    SearchResDTO.Combination combination,
    Long searchVersionId,
    @Nullable String destinationCityCode,
    @Nullable String destinationName,
    boolean domestic,
    SearchResDTO.FlightLeg outbound,
    SearchResDTO.@Nullable FlightLeg inbound,
    LocalDate checkIn,
    LocalDate checkOut,
    SupplierOffer flightOffer,
    SupplierOffer stayOffer) {

  /** 검색 공급사와 그 공급사의 상품 번호. 주문이 예약할 때 쓴다. */
  public record SupplierOffer(String source, String offerId) {}

  /** 여행을 떠나는 날. 가는 편 출발일이다(내 여행의 떠나는 날과 같다). */
  public LocalDate startsOn() {
    return outbound.departingAt().toLocalDate();
  }

  /** 여행이 끝나는 날. 오는 편 도착일이고, 편도면 체크아웃 날이다(내 여행의 끝나는 날과 같다). */
  public LocalDate endsOn() {
    return inbound == null ? checkOut : inbound.arrivingAt().toLocalDate();
  }
}
