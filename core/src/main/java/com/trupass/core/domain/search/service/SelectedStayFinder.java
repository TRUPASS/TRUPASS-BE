package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.exception.CombinationErrorCode;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 검색 결과에서 지금 고른 조합의 숙소를 읽는다. 장소 추천(domain/place)이 숙소 좌표와 체험 문장을 얻는 창구다. 장소 도메인이 검색 리포지토리를 직접 쓰지 않게
 * 한다(규칙 4).
 *
 * <p>내 검색만 읽는다. 남의 검색은 없는 검색과 같이 {@code SEARCH404_1}이다. 조합은 검색이 끝나야 생기므로, 끝나지 않았거나 실패한 버전은 {@code
 * COMBINATION404_1}이다.
 */
@Component
public class SelectedStayFinder {
  private final SearchVersionFinder finder;
  private final SearchCombinationRepository combinationRepository;
  private final SearchStayOfferRepository stayOfferRepository;

  SelectedStayFinder(
      SearchVersionFinder finder,
      SearchCombinationRepository combinationRepository,
      SearchStayOfferRepository stayOfferRepository) {
    this.finder = finder;
    this.combinationRepository = combinationRepository;
    this.stayOfferRepository = stayOfferRepository;
  }

  /**
   * 고른 숙소.
   *
   * @param searchVersionId 검색 버전 id(장소 추천을 이 버전에 묶는다).
   * @param cityCode 목적지 도시 코드(TYO 등).
   * @param experienceSentence 새 검색 화면에서 적은 체험 문장. 비어 있을 수 있다.
   * @param latitude 숙소 위도. 공급사가 주지 않았으면 {@code null}.
   * @param longitude 숙소 경도. 공급사가 주지 않았으면 {@code null}.
   */
  public record SelectedStay(
      Long searchId,
      int versionNo,
      Long searchVersionId,
      String cityCode,
      String experienceSentence,
      Long stayOfferId,
      String hotelName,
      Double latitude,
      Double longitude,
      String address) {}

  @Transactional(readOnly = true)
  public SelectedStay find(Long userId, Long searchId, int versionNo) {
    SearchVersion version = finder.version(userId, searchId, versionNo).version();
    SearchCombination combination =
        combinationRepository
            .findBySearchVersionId(version.getId())
            .orElseThrow(() -> new GeneralException(CombinationErrorCode.COMBINATION_NOT_FOUND));
    SearchStayOffer stay =
        stayOfferRepository
            .findByIdAndSearchVersionId(combination.getStayOfferId(), version.getId())
            .orElseThrow(() -> new GeneralException(CombinationErrorCode.COMBINATION_NOT_FOUND));
    return new SelectedStay(
        version.getSearchId(),
        version.getVersionNo(),
        version.getId(),
        version.getDestinationCityCode(),
        version.getExperienceSentence(),
        stay.getId(),
        stay.getHotelName(),
        stay.getLatitude(),
        stay.getLongitude(),
        stay.getAddress());
  }
}
