package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.event.SearchChangedEvent;
import com.trupass.core.domain.search.exception.CombinationErrorCode;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 조합 변경. 금액을 다루는 코드라 리뷰어 2명.
 *
 * <p>FE가 보낸 금액은 받지 않는다. 고른 후보가 이 검색 버전의 후보인지 확인하고, 금액은 저장된 후보 원화 가격으로 다시 계산한다.
 *
 * <p>바꾸기는 트랜잭션 하나로 하고, 좌표가 없는 숙소의 위치 찾기(외부 호출)는 트랜잭션이 끝난 뒤에 한다(규칙 6).
 */
@Service
public class SearchCombinationService {
  private final SearchVersionFinder finder;
  private final SearchCombinationRepository combinationRepository;
  private final SearchFlightOfferRepository flightOfferRepository;
  private final SearchStayOfferRepository stayOfferRepository;
  private final StayGeocoder stayGeocoder;
  private final TransactionTemplate transaction;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  public SearchCombinationService(
      SearchVersionFinder finder,
      SearchCombinationRepository combinationRepository,
      SearchFlightOfferRepository flightOfferRepository,
      SearchStayOfferRepository stayOfferRepository,
      StayGeocoder stayGeocoder,
      PlatformTransactionManager transactionManager,
      ApplicationEventPublisher events,
      Clock clock) {
    this.finder = finder;
    this.combinationRepository = combinationRepository;
    this.flightOfferRepository = flightOfferRepository;
    this.stayOfferRepository = stayOfferRepository;
    this.stayGeocoder = stayGeocoder;
    this.transaction = new TransactionTemplate(transactionManager);
    this.events = events;
    this.clock = clock;
  }

  /**
   * 항공·숙소를 바꾼다. 같은 값을 다시 보내도 결과가 같다(수정 시각만 바뀐다).
   *
   * <ul>
   *   <li>추가 선택을 보내면 {@code COMBINATION400_3}(아직 없다).
   *   <li>검색이 끝나지 않았으면 {@code COMBINATION409_1}.
   *   <li>이 버전의 후보가 아니면 {@code COMBINATION400_1}(항공)·{@code COMBINATION400_2}(숙소).
   *   <li>숙소 날짜가 항공 일정(가는 편 도착일 ~ 오는 편 출발일)과 다르면 {@code COMBINATION400_4}. 날짜가 없는 예전 후보는 보지 않는다.
   * </ul>
   *
   * <p>다른 조합으로 바꾸면 이 검색의 자동 결제가 멈춘다({@link SearchChangedEvent}).
   *
   * <p>고른 숙소에 좌표가 없으면 바꾼 뒤 이름으로 찾아 채운다. 못 찾아도 실패하지 않는다.
   */
  public SearchResDTO.Combination change(
      Long userId, Long searchId, int versionNo, SearchReqDTO.ChangeCombination request) {
    Changed changed =
        transaction.execute(status -> changeInTransaction(userId, searchId, versionNo, request));
    return stayGeocoder.fill(changed.combination(), changed.cityCode());
  }

  /** 바꾼 조합과 목적지 도시 코드(위치 찾기에 쓴다). */
  private record Changed(SearchResDTO.Combination combination, String cityCode) {}

  private Changed changeInTransaction(
      Long userId, Long searchId, int versionNo, SearchReqDTO.ChangeCombination request) {
    if (request.addonIds() != null && !request.addonIds().isEmpty()) {
      throw new GeneralException(CombinationErrorCode.ADDON_NOT_SUPPORTED);
    }
    SearchVersion version = finder.version(userId, searchId, versionNo).version();
    if (version.getStatus() != SearchStatus.COMPLETED) {
      throw new GeneralException(CombinationErrorCode.SEARCH_NOT_COMPLETED);
    }
    SearchFlightOffer flight =
        flightOfferRepository
            .findByIdAndSearchVersionId(request.flightOfferId(), version.getId())
            .orElseThrow(
                () -> new GeneralException(CombinationErrorCode.FLIGHT_OFFER_NOT_IN_SEARCH));
    SearchStayOffer stay =
        stayOfferRepository
            .findByIdAndSearchVersionId(request.stayOfferId(), version.getId())
            .orElseThrow(() -> new GeneralException(CombinationErrorCode.STAY_OFFER_NOT_IN_SEARCH));
    if (!datesMatch(flight, stay)) {
      throw new GeneralException(CombinationErrorCode.STAY_DATES_MISMATCH);
    }
    SearchCombination combination =
        combinationRepository
            .findBySearchVersionId(version.getId())
            .orElseThrow(() -> new GeneralException(CombinationErrorCode.COMBINATION_NOT_FOUND));

    boolean changed =
        !combination.getFlightOfferId().equals(flight.getId())
            || !combination.getStayOfferId().equals(stay.getId());
    combination.change(flight, stay, Money.krw(0), clock.instant());
    combinationRepository.flush();
    if (changed) {
      events.publishEvent(new SearchChangedEvent(searchId, SearchChangedEvent.Change.COMBINATION));
    }
    return new Changed(
        SearchResponseMapper.combination(version, combination, flight, stay),
        version.getDestinationCityCode());
  }

  /** 숙소 날짜가 항공 일정과 같은지. 어느 쪽이든 날짜가 없으면(예전 후보) 맞는 것으로 본다. */
  private static boolean datesMatch(SearchFlightOffer flight, SearchStayOffer stay) {
    ResultRanker.StayDates dates = SearchResponseMapper.stayDates(flight);
    if (dates == null || stay.getCheckinDate() == null || stay.getCheckoutDate() == null) {
      return true;
    }
    return dates.checkin().equals(stay.getCheckinDate())
        && dates.checkout().equals(stay.getCheckoutDate());
  }
}
