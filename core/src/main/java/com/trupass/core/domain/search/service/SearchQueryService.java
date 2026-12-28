package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchAlternative;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchOption;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.AiPickStatus;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.exception.CombinationErrorCode;
import com.trupass.core.domain.search.repository.SearchAlternativeRepository;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchConditionRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.repository.SearchFlightStayRepository;
import com.trupass.core.domain.search.repository.SearchOptionRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 검색 조회(진행 상태·요청 표·선택한 조합·결과 화면·검색 기록). 내 검색만 보인다. */
@Service
@Transactional(readOnly = true)
public class SearchQueryService {
  private static final String CURRENCY = "KRW";

  /** 요청한 날짜의 조합 아래, 대안 위에 보여 줄 안내. */
  private static final String ALTERNATIVES_NOTICE =
      "요청한 날짜에는 예산 안 조합이 없습니다. 날짜를 조정하면 예산에 맞출 수 있습니다.";

  /** 지원 도시가 있는 나라만. 도시 목록(CityCatalog)과 같이 늘린다. 해외 나라는 여행 정보 조회 표에도 넣는다. */
  static final Map<String, String> COUNTRY_NAMES =
      Map.of(
          "KR", "대한민국",
          "JP", "일본",
          "TH", "태국",
          "TW", "대만",
          "HK", "홍콩",
          "SG", "싱가포르",
          "VN", "베트남");

  /** 최근 검색에서 다시 열 수 있는 버전의 상태. 실패 · 취소한 버전은 열 화면이 없다. */
  private static final List<SearchStatus> REOPENABLE =
      List.of(SearchStatus.COMPLETED, SearchStatus.IN_PROGRESS, SearchStatus.NEEDS_INPUT);

  private final SearchVersionFinder finder;
  private final SearchConditionRepository conditionRepository;
  private final SearchCombinationRepository combinationRepository;
  private final SearchFlightOfferRepository flightOfferRepository;
  private final SearchStayOfferRepository stayOfferRepository;
  private final SearchFlightStayRepository flightStayRepository;
  private final SearchOptionRepository optionRepository;
  private final SearchAlternativeRepository alternativeRepository;
  private final SearchActivityLog activities;
  private final SearchVersionRepository versionRepository;
  private final CityCatalog cities;
  private final FlightSearchClient flightSearchClient;
  private final StaySearchClient staySearchClient;
  private final DestinationInfoService destinationInfo;
  private final StayGeocoder stayGeocoder;

  public SearchQueryService(
      SearchVersionFinder finder,
      SearchConditionRepository conditionRepository,
      SearchCombinationRepository combinationRepository,
      SearchFlightOfferRepository flightOfferRepository,
      SearchStayOfferRepository stayOfferRepository,
      SearchFlightStayRepository flightStayRepository,
      SearchOptionRepository optionRepository,
      SearchAlternativeRepository alternativeRepository,
      SearchActivityLog activities,
      SearchVersionRepository versionRepository,
      CityCatalog cities,
      FlightSearchClient flightSearchClient,
      StaySearchClient staySearchClient,
      DestinationInfoService destinationInfo,
      StayGeocoder stayGeocoder) {
    this.finder = finder;
    this.conditionRepository = conditionRepository;
    this.combinationRepository = combinationRepository;
    this.flightOfferRepository = flightOfferRepository;
    this.stayOfferRepository = stayOfferRepository;
    this.flightStayRepository = flightStayRepository;
    this.optionRepository = optionRepository;
    this.alternativeRepository = alternativeRepository;
    this.activities = activities;
    this.versionRepository = versionRepository;
    this.cities = cities;
    this.flightSearchClient = flightSearchClient;
    this.staySearchClient = staySearchClient;
    this.destinationInfo = destinationInfo;
    this.stayGeocoder = stayGeocoder;
  }

  /**
   * 검색 중 화면이 1.5초마다 읽는다. 문장 해석이 끝나기 전에는 조건 칸이 null이다.
   *
   * <p>과정({@code activities})을 읽지 못해도 상태는 준다. 그 실패가 전체를 되돌리지 않게 트랜잭션 없이 저장소마다 따로 읽는다.
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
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
        v.getCompletedAt(),
        questions(v),
        activities.list(v.getId()).stream()
            .map(a -> new SearchResDTO.Activity(a.getText(), a.getCreatedAt()))
            .toList());
  }

  private static List<SearchResDTO.Question> questions(SearchVersion v) {
    return v.needsInput()
        ? PendingInputJson.questions(v.getPendingQuestions()).stream()
            .map(SearchResponseMapper::question)
            .toList()
        : List.of();
  }

  /** 결과 화면의 요청 표. */
  public SearchResDTO.VersionDetail version(Long userId, Long searchId, int versionNo) {
    SearchVersionFinder.Owned owned = finder.version(userId, searchId, versionNo);
    SearchVersion v = owned.version();
    List<SearchResDTO.Condition> conditions =
        conditionRepository.findBySearchVersionIdOrderBySortOrderAsc(v.getId()).stream()
            .map(SearchResponseMapper::condition)
            .toList();
    String destinationCode =
        cities.byCode(v.getDestinationCityCode()).map(CityCatalog.City::countryCode).orElse(null);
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
        v.getCompletedAt(),
        destinationInfo.lookup(destinationCode, countryName(destinationCode)));
  }

  /** 내 검색의 버전인지 본다. 아니면 {@code SEARCH404_1} · {@code SEARCH404_2}. */
  public void requireVersion(Long userId, Long searchId, int versionNo) {
    finder.version(userId, searchId, versionNo);
  }

  /** 문장에 적은 예산(항공 + 숙소, 원). 말하지 않았으면 비어 있다. */
  public Optional<Long> budget(Long userId, Long searchId, int versionNo) {
    return Optional.ofNullable(
        finder.version(userId, searchId, versionNo).version().getBudgetAmount());
  }

  /**
   * 지금 선택한 조합. 검색이 끝나면 1순위 추천이 기본으로 들어가 있다. 끝나기 전이나 실패했으면 {@code COMBINATION404_1}.
   *
   * <p>숙소에 좌표가 없으면 이름으로 찾아 채운다(외부 호출이라 트랜잭션 밖에서 한다. 읽기는 저장소마다 짧은 트랜잭션이다). 못 찾아도 실패하지 않는다.
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public SearchResDTO.Combination combination(Long userId, Long searchId, int versionNo) {
    return combination(selected(userId, searchId, versionNo));
  }

  /**
   * 지금 고른 여행 전체(조합과 항공 · 숙소 일정). 주문이 여행을 복사해 둘 때 쓴다. 실패는 {@link #combination}과 같다. 숙소 좌표는 공급사가 준 것만
   * 담는다(없으면 null).
   *
   * <p>예전에 저장한 숙소라 체크인 · 체크아웃 날짜가 없으면 가는 편 도착일부터 숙박 수만큼으로 본다.
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public SelectedTrip selectedTrip(Long userId, Long searchId, int versionNo) {
    Selected selected = selected(userId, searchId, versionNo);
    SearchVersion v = selected.version();
    SearchFlightOffer flight = selected.flight();
    SearchStayOffer stay = selected.stay();
    LocalDate checkIn =
        stay.getCheckinDate() != null
            ? stay.getCheckinDate()
            : flight.getOutbound().arrivingAt().toLocalDate();
    LocalDate checkOut =
        stay.getCheckoutDate() != null
            ? stay.getCheckoutDate()
            : checkIn.plusDays(stay.getNights());
    return new SelectedTrip(
        // 이름으로 좌표를 찾아 채우지 않는다. 주문에 오래 남는 값인데, Google Places로 찾은 좌표는 30일까지만 저장할 수 있다.
        SearchResponseMapper.combination(v, selected.combination(), flight, stay),
        v.getId(),
        v.getDestinationCityCode(),
        cities
            .byCode(v.getDestinationCityCode())
            .map(CityCatalog.City::nameKo)
            .orElse(v.getDestinationText()),
        domestic(v),
        SearchResponseMapper.leg(flight.getOutbound()),
        flight.getInbound() == null ? null : SearchResponseMapper.leg(flight.getInbound()),
        checkIn,
        checkOut,
        new SelectedTrip.SupplierOffer(flight.getSource(), flight.getExternalOfferId()),
        new SelectedTrip.SupplierOffer(stay.getSource(), stay.getExternalOfferId()));
  }

  private boolean domestic(SearchVersion v) {
    Optional<String> origin =
        cities.byCode(v.getOriginCityCode()).map(CityCatalog.City::countryCode);
    return origin.isPresent()
        && origin.equals(
            cities.byCode(v.getDestinationCityCode()).map(CityCatalog.City::countryCode));
  }

  /** 한 번에 읽은 조합과 그 항공 · 숙소. */
  private record Selected(
      SearchVersion version,
      SearchCombination combination,
      SearchFlightOffer flight,
      SearchStayOffer stay) {}

  private SearchResDTO.Combination combination(Selected s) {
    return stayGeocoder.fill(
        SearchResponseMapper.combination(s.version(), s.combination(), s.flight(), s.stay()),
        s.version().getDestinationCityCode());
  }

  private Selected selected(Long userId, Long searchId, int versionNo) {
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
    return new Selected(v, combination, flight, stay);
  }

  /**
   * 결과 화면 한 장. 추천 항공 1–3순위와, 항공마다 그 일정에 맞춘 추천 숙소 1–3순위. 그 뒤 순위는 더보기({@code moreFlights}, {@code
   * moreStays})로 나눠 준다. AI 추천 조합은 {@code aiPicks}에, 예산에 맞춘 대안은 {@code alternatives}에 따로 준다. 지금 고른
   * 조합은 {@code GET …/combination}으로 읽는다. 끝나기 전에는 항공 목록이 비어 있다(에러가 아니다).
   */
  public SearchResDTO.Offers offers(Long userId, Long searchId, int versionNo) {
    SearchVersion v = finder.version(userId, searchId, versionNo).version();
    RankedView view =
        v.getStatus() == SearchStatus.COMPLETED
            ? rankedFlights(v.getId(), previousHotelIds(searchId, versionNo))
            : RankedView.EMPTY;
    List<SearchResDTO.OfferFlight> ranked = view.flights();
    AiPicksView ai = v.getStatus() == SearchStatus.COMPLETED ? aiPicks(v) : AiPicksView.NONE;
    AlternativesView alternatives =
        v.getStatus() == SearchStatus.COMPLETED ? alternatives(v) : AlternativesView.EMPTY;
    return new SearchResDTO.Offers(
        searchId,
        v.getVersionNo(),
        v.getStatus().name(),
        v.getAdultCount(),
        v.getNights(),
        v.getBudgetAmount(),
        CURRENCY,
        v.getPriceCheckedAt(),
        SearchResponseMapper.dataNotice(
            ranked,
            ai.stays(),
            alternatives.alternatives(),
            view.converted() || ai.converted() || alternatives.converted()),
        v.getNotices(),
        ranked.stream().filter(flight -> flight.rank() <= ResultRanker.FLIGHT_RANKS).toList(),
        ranked.stream().filter(flight -> flight.rank() > ResultRanker.FLIGHT_RANKS).toList(),
        ai.picks(),
        alternatives.alternatives(),
        alternatives.alternatives().isEmpty() ? null : ALTERNATIVES_NOTICE);
  }

  private AlternativesView alternatives(SearchVersion v) {
    List<SearchAlternative> saved =
        alternativeRepository.findBySearchVersionIdOrderByRankAsc(v.getId());
    if (saved.isEmpty()) {
      return AlternativesView.EMPTY;
    }
    Map<Long, SearchFlightOffer> flights =
        flightOfferRepository
            .findAllById(saved.stream().map(SearchAlternative::getFlightOfferId).toList())
            .stream()
            .collect(Collectors.toMap(SearchFlightOffer::getId, Function.identity()));
    Map<Long, SearchStayOffer> stays =
        stayOfferRepository
            .findAllById(saved.stream().map(SearchAlternative::getStayOfferId).toList())
            .stream()
            .collect(Collectors.toMap(SearchStayOffer::getId, Function.identity()));
    return new AlternativesView(
        saved.stream()
            .map(a ->
                SearchResponseMapper.alternative(
                    v, a, flights.get(a.getFlightOfferId()), stays.get(a.getStayOfferId())))
            .toList(),
        flights.values().stream().anyMatch(f -> !CURRENCY.equals(f.getPriceCurrency()))
            || stays.values().stream().anyMatch(s -> !CURRENCY.equals(s.getPriceCurrency())));
  }

  /** 예산에 맞춘 대안과, 그 항공 · 숙소 중 환율로 원화로 바꾼 요금이 있는지. */
  private record AlternativesView(List<SearchResDTO.Alternative> alternatives, boolean converted) {
    static final AlternativesView EMPTY = new AlternativesView(List.of(), false);
  }

  /** 저장해 둔 AI 추천 조합. 상태 칸이 생기기 전에 끝난 버전은 조합이 있는지로 상태를 정한다. */
  private AiPicksView aiPicks(SearchVersion v) {
    List<SearchOption> options = optionRepository.findBySearchVersionIdOrderByRankAsc(v.getId());
    Map<Long, SearchStayOffer> stays =
        stayOfferRepository
            .findAllById(options.stream().map(SearchOption::getStayOfferId).distinct().toList())
            .stream()
            .collect(Collectors.toMap(SearchStayOffer::getId, Function.identity()));
    AiPickStatus status = v.getAiPickStatus();
    if (status == null) {
      status = options.isEmpty() ? AiPickStatus.FAILED : AiPickStatus.READY;
    }
    return new AiPicksView(
        new SearchResDTO.AiPicks(
            status,
            v.getSummary(),
            options.stream()
                .map(option ->
                    SearchResponseMapper.aiPick(v, option, stays.get(option.getStayOfferId())))
                .toList()),
        stays.values().stream().anyMatch(stay -> !CURRENCY.equals(stay.getPriceCurrency())));
  }

  /**
   * AI 추천 조합과, 그 숙소 중 환율로 원화로 바꾼 요금이 있는지. 항공은 모두 순위에 있어 {@link RankedView}가 본다.
   *
   * @param picks 끝난 버전이 아니면 null.
   */
  private record AiPicksView(SearchResDTO.AiPicks picks, boolean converted) {
    static final AiPicksView NONE = new AiPicksView(null, false);

    List<SearchResDTO.AiPickStay> stays() {
      return picks == null
          ? List.of()
          : picks.combinations().stream().map(SearchResDTO.AiPick::stay).toList();
    }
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

  /** 새 검색 화면의 최근 검색. 검색마다 다시 열 버전 하나를 최근에 시작한 것부터 준다. 실패 · 취소한 버전만 있는 검색은 뺀다. */
  public List<SearchResDTO.RecentSearch> recent(Long userId, int limit) {
    return versionRepository
        .findLatestPerSearchByUserIdAndStatusIn(userId, REOPENABLE, Limit.of(limit))
        .stream()
        .map(v ->
            new SearchResDTO.RecentSearch(
                v.getSearchId(),
                v.getVersionNo(),
                v.getStatus().name(),
                v.getFlightSentence(),
                v.getStaySentence(),
                v.getExperienceSentence(),
                v.getDestinationText(),
                v.getDepartureDate(),
                v.getReturnDate(),
                v.getNights(),
                v.getAdultCount(),
                v.getStartedAt()))
        .toList();
  }

  /**
   * 순위가 있는 항공 전부(추천과 더보기). 항공마다 숙소는 추천({@code stays})과 더보기({@code moreStays})로 나눈다.
   *
   * @param previousHotelIds 앞 버전 추천에 있던 호텔 id. 첫 검색이면 null.
   */
  private RankedView rankedFlights(Long versionId, Set<String> previousHotelIds) {
    List<SearchFlightOffer> flights =
        flightOfferRepository.findBySearchVersionIdAndResultRankNotNullOrderByResultRankAsc(
            versionId);
    Map<Long, List<SearchFlightStay>> linksByFlight = linksByFlight(versionId);
    Map<Long, SearchStayOffer> staysById = linkedStays(linksByFlight);
    boolean converted =
        flights.stream().anyMatch(flight -> !CURRENCY.equals(flight.getPriceCurrency()))
            || flights.stream()
                .flatMap(flight -> linksByFlight.getOrDefault(flight.getId(), List.of()).stream())
                .map(link -> staysById.get(link.getStayOfferId()))
                .filter(Objects::nonNull)
                .anyMatch(stay -> !CURRENCY.equals(stay.getPriceCurrency()));
    List<SearchResDTO.OfferFlight> ranked =
        flights.stream()
            .map(flight -> {
              List<SearchResDTO.OfferStay> stays =
                  linksByFlight.getOrDefault(flight.getId(), List.of()).stream()
                      .filter(link -> staysById.containsKey(link.getStayOfferId()))
                      .map(link ->
                          SearchResponseMapper.offerStay(
                              flight.getResultRank(),
                              link,
                              staysById.get(link.getStayOfferId()),
                              previousHotelIds))
                      .toList();
              return SearchResponseMapper.offerFlight(
                  flight,
                  stays.stream().filter(stay -> stay.rank() <= ResultRanker.STAY_RANKS).toList(),
                  stays.stream().filter(stay -> stay.rank() > ResultRanker.STAY_RANKS).toList());
            })
            .toList();
    return new RankedView(ranked, converted);
  }

  /**
   * 순위가 있는 항공 전부와, 그중 환율로 원화로 바꾼 요금이 있는지.
   *
   * @param converted 순위가 있는 항공이나 그 항공에 붙은 숙소 중 원화가 아닌 요금이 있으면 true.
   */
  record RankedView(List<SearchResDTO.OfferFlight> flights, boolean converted) {
    static final RankedView EMPTY = new RankedView(List.of(), false);
  }

  /**
   * 앞의 가장 가까운 끝난 버전에서 추천으로 보였던 호텔 id(추천 항공 1–3순위의 추천 숙소 1–3순위). 앞 버전이 실패했으면 그 앞 버전과 비교한다. 첫 검색이거나
   * 끝난 앞 버전이 없으면 null.
   *
   * <p>더보기 숙소는 넣지 않는다. 더보기까지 넣으면 앞 버전에서 넘겨 볼 수 있던 호텔이 수십 곳이라 새 버전 추천이 거의 다 "새 호텔 아님"이 된다.
   */
  private Set<String> previousHotelIds(Long searchId, int versionNo) {
    if (versionNo <= 1) {
      return null;
    }
    return versionRepository.findBySearchIdOrderByVersionNoDesc(searchId).stream()
        .filter(v -> v.getVersionNo() < versionNo)
        .filter(v -> v.getStatus() == SearchStatus.COMPLETED)
        .findFirst()
        .map(previous -> recommendedHotelIds(previous.getId()))
        .orElse(null);
  }

  private Set<String> recommendedHotelIds(Long versionId) {
    Set<Long> recommendedFlightIds =
        flightOfferRepository
            .findBySearchVersionIdAndResultRankNotNullOrderByResultRankAsc(versionId)
            .stream()
            .filter(flight -> flight.getResultRank() <= ResultRanker.FLIGHT_RANKS)
            .map(SearchFlightOffer::getId)
            .collect(Collectors.toSet());
    Map<Long, List<SearchFlightStay>> recommendedLinks =
        linksByFlight(versionId).entrySet().stream()
            .filter(entry -> recommendedFlightIds.contains(entry.getKey()))
            .collect(
                Collectors.toMap(
                    Map.Entry::getKey,
                    entry ->
                        entry.getValue().stream()
                            .filter(link -> link.getStayRank() <= ResultRanker.STAY_RANKS)
                            .toList()));
    return linkedStays(recommendedLinks).values().stream()
        .map(SearchStayOffer::getHotelId)
        .collect(Collectors.toSet());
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

  /**
   * 지금 단계에서 기다리는 출처. 항공과 숙소는 동시에 찾지만 화면은 한 단계씩 보여 준다. 이름은 켜져 있는 검색 클라이언트가 알려 준다(예: 기본 설정이면
   * "Duffel(테스트)", Kiwi.com을 켜면 "Kiwi.com"도).
   */
  private List<String> providerNames(SearchVersion v) {
    if (!v.isInProgress()) {
      return List.of();
    }
    return switch (v.getProgressStep()) {
      case FLIGHT -> flightSearchClient.providerNames();
      case STAY -> staySearchClient.providerNames();
      case PARSING, SUMMARY -> List.of();
    };
  }

  private static String countryName(String countryCode) {
    return countryCode == null ? null : COUNTRY_NAMES.get(countryCode);
  }
}
