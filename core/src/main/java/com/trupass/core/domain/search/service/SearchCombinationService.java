package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchReqDTO;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.exception.CombinationErrorCode;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 조합 변경. 금액을 다루는 코드라 리뷰어 2명.
 *
 * <p>FE가 보낸 금액은 받지 않는다. 고른 후보가 이 검색 버전의 후보인지 확인하고, 금액은 저장된 후보 원화 가격으로 다시 계산한다.
 */
@Service
public class SearchCombinationService {
  private final SearchVersionFinder finder;
  private final SearchCombinationRepository combinationRepository;
  private final SearchFlightOfferRepository flightOfferRepository;
  private final SearchStayOfferRepository stayOfferRepository;
  private final Clock clock;

  public SearchCombinationService(
      SearchVersionFinder finder,
      SearchCombinationRepository combinationRepository,
      SearchFlightOfferRepository flightOfferRepository,
      SearchStayOfferRepository stayOfferRepository,
      Clock clock) {
    this.finder = finder;
    this.combinationRepository = combinationRepository;
    this.flightOfferRepository = flightOfferRepository;
    this.stayOfferRepository = stayOfferRepository;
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
   */
  @Transactional
  public SearchResDTO.Combination change(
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

    combination.change(flight, stay, Money.krw(0), clock.instant());
    combinationRepository.flush();
    return SearchResponseMapper.combination(version, combination, flight, stay);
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
