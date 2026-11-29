package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.exception.CombinationErrorCode;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchConditionRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.repository.SearchFlightStayRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 검색 조회(진행 상태·요청 표·선택한 조합·결과 화면·검색 기록). 내 검색만 보인다. */
@Service
@Transactional(readOnly = true)
public class SearchQueryService {
  private static final String CURRENCY = "KRW";

  /** 지원 도시가 있는 나라만. 도시 목록(CityCatalog)과 같이 늘린다. */
  private static final Map<String, String> COUNTRY_NAMES =
      Map.of(
          "KR", "대한민국",
          "JP", "일본",
          "TH", "태국",
          "TW", "대만",
          "HK", "홍콩",
          "SG", "싱가포르",
          "VN", "베트남");

  private final SearchVersionFinder finder;
  private final SearchConditionRepository conditionRepository;
  private final SearchCombinationRepository combinationRepository;
  private final SearchFlightOfferRepository flightOfferRepository;
  private final SearchStayOfferRepository stayOfferRepository;
  private final SearchFlightStayRepository flightStayRepository;
  private final SearchVersionRepository versionRepository;
  private final CityCatalog cities;

  public SearchQueryService(
      SearchVersionFinder finder,
      SearchConditionRepository conditionRepository,
      SearchCombinationRepository combinationRepository,
      SearchFlightOfferRepository flightOfferRepository,
      SearchStayOfferRepository stayOfferRepository,
      SearchFlightStayRepository flightStayRepository,
      SearchVersionRepository versionRepository,
      CityCatalog cities) {
    this.finder = finder;
    this.conditionRepository = conditionRepository;
    this.combinationRepository = combinationRepository;
    this.flightOfferRepository = flightOfferRepository;
    this.stayOfferRepository = stayOfferRepository;
    this.flightStayRepository = flightStayRepository;
    this.versionRepository = versionRepository;
    this.cities = cities;
  }

  /** 검색 중 화면이 1.5초마다 읽는다. 문장 해석이 끝나기 전에는 조건 칸이 null이다. */
  public SearchResDTO.Progress progress(Long userId, Long searchId, int versionNo) {
    SearchVersion v = finder.version(userId, searchId, versionNo).version();
    Optional<CityCatalog.City> origin = cities.byCode(v.getOriginCityCode());
    Optional<CityCatalog.City> destination = cities.byCode(v.getDestinationCityCode());
    String originCountryCode = origin.map(CityCatalog.City::countryCode).orElse(null);
    String destinationCountryCode = destination.map(CityCatalog.City::countryCode).orElse(null);
    return new SearchResDTO.Progress(
        searchId,
        v.getVersionNo(),
        v.getStatus().name(),
        v.getProgressStep().name(),
        v.getFlightSentence(),
        v.getStaySentence(),
        v.getExperienceSentence(),
        v.getRevisionRequest(),
        countryName(originCountryCode),
        originCountryCode,
        origin.map(CityCatalog.City::nameKo).orElse(null),
        countryName(destinationCountryCode),
        destinationCountryCode,
        destination.map(CityCatalog.City::nameKo).orElse(v.getDestinationText()),
        v.getDepartureDate(),
        v.getDepartureDate(),
        v.getReturnDate(),
        v.getDepartTimeFrom(),
        v.getDepartTimeTo(),
        v.getAdultCount(),
        v.getNights(),
        v.getFlightOfferCount(),
        v.getStayOfferCount(),
        providerNames(v),
        v.getFailureCode(),
        v.getFailureReason(),
        v.getStartedAt(),
        v.getCompletedAt());
  }

  /** 결과 화면의 요청 표. */
  public SearchResDTO.VersionDetail version(Long userId, Long searchId, int versionNo) {
    SearchVersionFinder.Owned owned = finder.version(userId, searchId, versionNo);
    SearchVersion v = owned.version();
    List<SearchResDTO.Condition> conditions =
        conditionRepository.findBySearchVersionIdOrderBySortOrderAsc(v.getId()).stream()
            .map(SearchResponseMapper::condition)
            .toList();
    return new SearchResDTO.VersionDetail(
        searchId,
        v.getVersionNo(),
        v.getVersionNo() == owned.search().getLatestVersionNo(),
        v.getStatus().name(),
        v.getFlightSentence(),
        v.getStaySentence(),
        v.getExperienceSentence(),
        v.getRevisionRequest(),
        v.getChangeSummary(),
        conditions,
        v.getNotices(),
        v.getAdultCount(),
        v.getNights(),
        v.getBudgetAmount(),
        v.getPriceCheckedAt(),
        v.getStartedAt(),
        v.getCompletedAt());
  }

  /** 지금 선택한 조합. 검색이 끝나면 1순위 추천이 기본으로 들어가 있다. 끝나기 전이나 실패했으면 {@code COMBINATION404_1}. */
  public SearchResDTO.Combination combination(Long userId, Long searchId, int versionNo) {
    SearchVersion v = finder.version(userId, searchId, versionNo).version();
    SearchCombination combination =
        combinationRepository
            .findBySearchVersionId(v.getId())
            .orElseThrow(() -> new GeneralException(CombinationErrorCode.COMBINATION_NOT_FOUND));
    SearchFlightOffer flight =
        flightOfferRepository
            .findByIdAndSearchVersionId(combination.getFlightOfferId(), v.getId())
            .orElseThrow(() -> new GeneralException(CombinationErrorCode.COMBINATION_NOT_FOUND));
    SearchStayOffer stay =
        stayOfferRepository
            .findByIdAndSearchVersionId(combination.getStayOfferId(), v.getId())
            .orElseThrow(() -> new GeneralException(CombinationErrorCode.COMBINATION_NOT_FOUND));
    return SearchResponseMapper.combination(v, combination, flight, stay);
  }

  /**
   * 결과 화면 한 장. 항공 1–3순위와, 항공마다 그 일정에 맞춘 숙소 1–3순위. 지금 고른 조합은 {@code GET …/combination}으로 읽는다. 끝나기
   * 전에는 항공 목록이 비어 있다(에러가 아니다).
   */
  public SearchResDTO.Offers offers(Long userId, Long searchId, int versionNo) {
    SearchVersion v = finder.version(userId, searchId, versionNo).version();
    List<SearchResDTO.OfferFlight> flights =
        v.getStatus() == SearchStatus.COMPLETED
            ? rankedFlights(v.getId(), previousHotelIds(searchId, versionNo))
            : List.of();
    return new SearchResDTO.Offers(
        searchId,
        v.getVersionNo(),
        v.getStatus().name(),
        v.getAdultCount(),
        v.getNights(),
        v.getBudgetAmount(),
        CURRENCY,
        v.getPriceCheckedAt(),
        TripRecommendationService.DATA_NOTICE,
        v.getNotices(),
        flights);
  }

  /** 결과 화면 오른쪽 검색 기록. 최신 버전부터. */
  public List<SearchResDTO.VersionSummary> versions(Long userId, Long searchId) {
    finder.search(userId, searchId);
    return versionRepository.findBySearchIdOrderByVersionNoDesc(searchId).stream()
        .map(v ->
            new SearchResDTO.VersionSummary(
                v.getVersionNo(),
                v.getStatus().name(),
                v.getRevisionRequest(),
                v.getStartedAt(),
                v.getCompletedAt()))
        .toList();
  }

  /**
   * @param previousHotelIds 앞 버전 결과에 있던 호텔 id. 첫 검색이면 null.
   */
  private List<SearchResDTO.OfferFlight> rankedFlights(
      Long versionId, Set<String> previousHotelIds) {
    List<SearchFlightOffer> flights =
        flightOfferRepository.findBySearchVersionIdAndResultRankNotNullOrderByResultRankAsc(
            versionId);
    Map<Long, List<SearchFlightStay>> linksByFlight = linksByFlight(versionId);
    Map<Long, SearchStayOffer> staysById = linkedStays(linksByFlight);
    return flights.stream()
        .map(flight ->
            SearchResponseMapper.offerFlight(
                flight,
                linksByFlight.getOrDefault(flight.getId(), List.of()).stream()
                    .filter(link -> staysById.containsKey(link.getStayOfferId()))
                    .map(link ->
                        SearchResponseMapper.offerStay(
                            link, staysById.get(link.getStayOfferId()), previousHotelIds))
                    .toList()))
        .toList();
  }

  /** 앞의 가장 가까운 끝난 버전 결과 화면에 보였던 호텔 id. 앞 버전이 실패했으면 그 앞 버전과 비교한다. 첫 검색이거나 끝난 앞 버전이 없으면 null. */
  private Set<String> previousHotelIds(Long searchId, int versionNo) {
    if (versionNo <= 1) {
      return null;
    }
    return versionRepository.findBySearchIdOrderByVersionNoDesc(searchId).stream()
        .filter(v -> v.getVersionNo() < versionNo)
        .filter(v -> v.getStatus() == SearchStatus.COMPLETED)
        .findFirst()
        .map(previous ->
            linkedStays(linksByFlight(previous.getId())).values().stream()
                .map(SearchStayOffer::getHotelId)
                .collect(Collectors.toSet()))
        .orElse(null);
  }

  private Map<Long, List<SearchFlightStay>> linksByFlight(Long versionId) {
    return flightStayRepository
        .findBySearchVersionIdOrderByFlightOfferIdAscStayRankAsc(versionId)
        .stream()
        .collect(Collectors.groupingBy(SearchFlightStay::getFlightOfferId));
  }

  private Map<Long, SearchStayOffer> linkedStays(Map<Long, List<SearchFlightStay>> linksByFlight) {
    return stayOfferRepository
        .findAllById(
            linksByFlight.values().stream()
                .flatMap(List::stream)
                .map(SearchFlightStay::getStayOfferId)
                .distinct()
                .toList())
        .stream()
        .collect(Collectors.toMap(SearchStayOffer::getId, Function.identity()));
  }

  /** 지금 단계에서 기다리는 출처. 항공과 숙소는 동시에 찾지만 화면은 한 단계씩 보여 준다. */
  private static List<String> providerNames(SearchVersion v) {
    if (!v.isInProgress()) {
      return List.of();
    }
    return switch (v.getProgressStep()) {
      case FLIGHT -> List.of("Duffel(테스트)");
      case STAY -> List.of("LiteAPI(샌드박스)");
      case PARSING, SUMMARY -> List.of();
    };
  }

  private static String countryName(String countryCode) {
    return countryCode == null ? null : COUNTRY_NAMES.get(countryCode);
  }
}
