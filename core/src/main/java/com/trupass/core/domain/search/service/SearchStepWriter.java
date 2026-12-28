package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.Carrier;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightOffer;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightSegment;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightSlice;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.StayOffer;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchAlternative;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchCondition;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchOption;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.AiPickStatus;
import com.trupass.core.domain.search.entity.enums.ProgressStep;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.event.SearchFinishedEvent;
import com.trupass.core.domain.search.repository.SearchAlternativeRepository;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchConditionRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.repository.SearchFlightStayRepository;
import com.trupass.core.domain.search.repository.SearchOptionRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.domain.search.service.CandidateSelector.FlightCandidate;
import com.trupass.core.domain.search.service.CandidateSelector.StayCandidate;
import com.trupass.core.domain.search.service.ResultRanker.RankedFlight;
import com.trupass.core.domain.search.service.ResultRanker.RankedResults;
import com.trupass.core.domain.search.service.ResultRanker.RankedStay;
import com.trupass.core.domain.search.service.ResultRanker.StayDates;
import com.trupass.core.domain.trip.client.dto.AgentClientResDTO;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 비동기 검색의 단계마다 결과를 짧은 트랜잭션으로 저장한다.
 *
 * <p>모든 메서드는 검색 버전 행을 잠그고({@code SELECT … FOR UPDATE}) 아직 {@code IN_PROGRESS}일 때만 쓴다. 사용자가 그 사이에
 * 취소했으면 아무것도 쓰지 않고 false를 돌려준다. 그래서 취소한 검색이 완료나 실패로 덮어써지지 않는다.
 *
 * <p>외부 호출(AI, 항공·숙소 검색)은 이 클래스 밖에서 한다. 트랜잭션 안에서 수십 초씩 DB 연결을 잡고 있지 않기 위해서다. 호출하는 쪽에 트랜잭션이 있어도 따로
 * 커밋되도록 {@code REQUIRES_NEW}로 둔다.
 */
@Service
public class SearchStepWriter {
  static final String CABIN_ECONOMY = "ECONOMY";
  static final String NO_AI_PICK_NOTICE = "AI 추천을 만들지 못해 가격과 평점 등으로 고른 기본 추천만 보여 드립니다.";

  private final SearchVersionRepository versionRepository;
  private final SearchConditionRepository conditionRepository;
  private final SearchFlightOfferRepository flightOfferRepository;
  private final SearchStayOfferRepository stayOfferRepository;
  private final SearchFlightStayRepository flightStayRepository;
  private final SearchOptionRepository optionRepository;
  private final SearchAlternativeRepository alternativeRepository;
  private final SearchCombinationRepository combinationRepository;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  public SearchStepWriter(
      SearchVersionRepository versionRepository,
      SearchConditionRepository conditionRepository,
      SearchFlightOfferRepository flightOfferRepository,
      SearchStayOfferRepository stayOfferRepository,
      SearchFlightStayRepository flightStayRepository,
      SearchOptionRepository optionRepository,
      SearchAlternativeRepository alternativeRepository,
      SearchCombinationRepository combinationRepository,
      ApplicationEventPublisher events,
      Clock clock) {
    this.versionRepository = versionRepository;
    this.conditionRepository = conditionRepository;
    this.flightOfferRepository = flightOfferRepository;
    this.stayOfferRepository = stayOfferRepository;
    this.flightStayRepository = flightStayRepository;
    this.optionRepository = optionRepository;
    this.alternativeRepository = alternativeRepository;
    this.combinationRepository = combinationRepository;
    this.events = events;
    this.clock = clock;
  }

  /** 문장 해석이 끝났다. 조건과 요청 표 줄을 저장하고 항공 검색 단계로 넘긴다. */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean saveCriteria(Long versionId, SearchCriteria criteria) {
    SearchVersion version = lockInProgress(versionId);
    if (version == null) {
      return false;
    }
    version.applyCriteria(
        criteria.origin().code(),
        criteria.destination().code(),
        criteria.destination().nameKo(),
        criteria.departureDate(),
        criteria.returnDate(),
        criteria.nights(),
        criteria.adults(),
        criteria.budgetKrw(),
        criteria.minReviewScore() == null
            ? null
            : BigDecimal.valueOf(criteria.minReviewScore()).setScale(1, RoundingMode.HALF_UP),
        criteria.departurePeriod(),
        criteria.departureTimeFrom(),
        criteria.departureTimeTo(),
        criteria.assumptions());
    version.fixCriteria(PendingInputJson.write(FixedCriteria.of(criteria)));
    conditionRepository.saveAll(SearchConditionBuilder.build(versionId, criteria));
    version.moveTo(ProgressStep.FLIGHT);
    return true;
  }

  /** 조건이 부족해 검색을 멈추고 답을 기다린다. 검색이 끝난 것은 아니라서 끝났다고 알리지 않는다. */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean askBack(
      Long versionId, AgentClientResDTO.Requirements requirements, List<SearchQuestion> questions) {
    SearchVersion version = lockInProgress(versionId);
    if (version == null) {
      return false;
    }
    version.askBack(
        PendingInputJson.write(requirements), PendingInputJson.write(questions), clock.instant());
    return true;
  }

  /** 항공 검색이 끝났다(숙소는 아직 찾는 중일 수 있다). */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean flightsDone(Long versionId, int flightOfferCount) {
    SearchVersion version = lockInProgress(versionId);
    if (version == null) {
      return false;
    }
    version.recordFlightOfferCount(flightOfferCount);
    version.moveTo(ProgressStep.STAY);
    return true;
  }

  /** 숙소 검색도 끝났다. AI가 조합을 고르는 단계로 넘긴다. */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean staysDone(Long versionId, int stayOfferCount) {
    SearchVersion version = lockInProgress(versionId);
    if (version == null) {
      return false;
    }
    version.recordStayOfferCount(stayOfferCount);
    version.moveTo(ProgressStep.SUMMARY);
    return true;
  }

  /**
   * 결과 화면 순위, AI 추천 조합, 기본 선택 조합을 저장하고 검색을 끝낸다.
   *
   * <p>순위는 추천 항공 1–3순위와 더보기 항공 4순위 이후, 항공마다 추천 숙소 1–3순위와 더보기 숙소 4순위 이후를 같은 칸({@code result_rank},
   * {@code stay_rank})에 저장한다. 더보기는 태그가 없다. 조회할 때 순위로 추천과 더보기를 나눈다.
   *
   * <p>기본 선택은 1순위 항공 + 그 1순위 숙소다. {@code picks}의 조합은 {@link TripRecommendationService#toOptions}가
   * {@link RankedResults#forAgent()} 후보 key로 다시 찾아 만든 것이라 key가 모두 저장한 후보에 있다. AI 추천이 없으면 비어 있고 상태만
   * 저장한다. 기본 조합 금액은 저장한 후보 금액으로 {@link SearchCombination}이 다시 계산한다(돈 코드, 리뷰어 2명).
   *
   * <p>{@code alternatives}의 항공·숙소는 순위 없이 저장한다. 결과 목록에는 나오지 않고 조합 변경으로 고를 수 있다.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean complete(
      Long versionId,
      SearchCriteria criteria,
      RankedResults ranked,
      AiPicks picks,
      List<BudgetAlternative> alternatives,
      Instant priceCheckedAt) {
    SearchVersion version = lockInProgress(versionId);
    if (version == null) {
      return false;
    }
    List<SearchResDTO.Option> options = picks.options();
    Instant now = clock.instant();

    Map<String, SearchFlightOffer> flights = new HashMap<>();
    for (RankedFlight flight : ranked.allFlights()) {
      SearchFlightOffer entity =
          toFlightOffer(versionId, flight.candidate(), criteria, priceCheckedAt);
      entity.rank(flight.rank(), flight.tag(), truncate(flight.fitText(), 200));
      flights.put(flight.key(), flightOfferRepository.save(entity));
    }
    Map<String, SearchStayOffer> stays = new HashMap<>();
    for (RankedStay stay : ranked.distinctStays()) {
      SearchStayOffer entity =
          toStayOffer(versionId, stay.candidate(), stay.dates(), priceCheckedAt);
      stays.put(stay.key(), stayOfferRepository.save(entity));
    }
    // 취향 숙소는 AI가 고른 곳만 저장한다. 결과 화면 순위에는 넣지 않는다.
    StayDates topDates = ranked.flights().getFirst().dates();
    for (StayCandidate candidate : pickedTasteStays(ranked, options)) {
      if (!stays.containsKey(candidate.key())) {
        stays.put(
            candidate.key(),
            stayOfferRepository.save(toStayOffer(versionId, candidate, topDates, priceCheckedAt)));
      }
    }
    for (RankedFlight flight : ranked.allFlights()) {
      Long flightId = flights.get(flight.key()).getId();
      for (List<RankedStay> group : List.of(flight.stays(), flight.moreStays())) {
        for (RankedStay stay : group) {
          flightStayRepository.save(
              new SearchFlightStay(
                  versionId, flightId, stays.get(stay.key()).getId(), stay.rank(), stay.tag()));
        }
      }
    }

    for (SearchResDTO.Option option : options) {
      optionRepository.save(
          new SearchOption(
              versionId,
              option.rank(),
              flights.get(option.flight().key()).getId(),
              stays.get(option.stay().key()).getId(),
              truncate(option.title(), 200),
              option.reason(),
              option.totalKrw(),
              option.withinBudget(),
              now));
    }

    saveAlternatives(versionId, criteria, alternatives, priceCheckedAt, now);

    RankedFlight top = ranked.flights().getFirst();
    combinationRepository.save(
        new SearchCombination(
            versionId,
            flights.get(top.key()),
            stays.get(top.stays().getFirst().key()),
            Money.krw(0),
            now));

    List<SearchCondition> conditions =
        conditionRepository.findBySearchVersionIdOrderBySortOrderAsc(versionId);
    if (ranked.widenedDays() > 0) {
      SearchConditionBuilder.widen(conditions, criteria, ranked.widenedDays());
    }
    previousCompleted(version)
        .ifPresent(previous ->
            version.recordChangeSummary(
                SearchConditionBuilder.markChanges(
                    conditionRepository.findBySearchVersionIdOrderBySortOrderAsc(previous.getId()),
                    conditions)));
    version.addNotices(ranked.notes());
    if (picks.status() == AiPickStatus.FAILED) {
      version.addNotices(List.of(NO_AI_PICK_NOTICE));
    }
    version.recordAiPicks(picks.status(), picks.summary());
    version.complete(oldestFetch(ranked, options, alternatives, priceCheckedAt), now);
    publishFinished(version);
    return true;
  }

  /** 대안 후보의 key는 바꾼 날짜마다 F1, S1부터 다시 시작하므로, 순위 후보와 겹치지 않게 AF1, AS1로 바꿔 저장한다. */
  private void saveAlternatives(
      Long versionId,
      SearchCriteria criteria,
      List<BudgetAlternative> alternatives,
      Instant priceCheckedAt,
      Instant now) {
    int rank = 0;
    for (BudgetAlternative alternative : alternatives) {
      rank++;
      FlightCandidate flight =
          new FlightCandidate(
              "AF" + rank, alternative.flight().offer(), alternative.flight().priceKrw());
      StayCandidate stay =
          new StayCandidate("AS" + rank, alternative.stay().offer(), alternative.stay().priceKrw());
      alternativeRepository.save(
          new SearchAlternative(
              versionId,
              rank,
              alternative.kind(),
              flightOfferRepository
                  .save(toFlightOffer(versionId, flight, criteria, priceCheckedAt))
                  .getId(),
              stayOfferRepository
                  .save(toStayOffer(versionId, stay, alternative.dates(), priceCheckedAt))
                  .getId(),
              alternative.totalKrw(),
              now));
    }
  }

  /** 검색을 실패로 끝낸다. 이미 끝났거나 취소됐으면 그대로 둔다. */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean fail(Long versionId, String failureCode, String failureReason) {
    SearchVersion version = lockInProgress(versionId);
    if (version == null) {
      return false;
    }
    version.fail(truncate(failureCode, 32), truncate(failureReason, 500), clock.instant());
    publishFinished(version);
    return true;
  }

  private void publishFinished(SearchVersion version) {
    events.publishEvent(
        new SearchFinishedEvent(
            version.getSearchId(), version.getVersionNo(), version.getStatus()));
  }

  /** 수정 요청으로 만든 버전이면 그 앞의 가장 가까운 끝난 버전. 첫 검색이면 없다. */
  private Optional<SearchVersion> previousCompleted(SearchVersion version) {
    if (version.getVersionNo() <= 1) {
      return Optional.empty();
    }
    return versionRepository.findBySearchIdOrderByVersionNoDesc(version.getSearchId()).stream()
        .filter(v -> v.getVersionNo() < version.getVersionNo())
        .filter(v -> v.getStatus() == SearchStatus.COMPLETED)
        .findFirst();
  }

  private SearchVersion lockInProgress(Long versionId) {
    return versionRepository
        .findByIdForUpdate(versionId)
        .filter(SearchVersion::isInProgress)
        .orElse(null);
  }

  /** AI가 조합에 쓴 취향 숙소. */
  private static List<StayCandidate> pickedTasteStays(
      RankedResults ranked, List<SearchResDTO.Option> options) {
    Set<String> picked =
        options.stream().map(option -> option.stay().key()).collect(Collectors.toSet());
    return ranked.tasteStays().stream().filter(stay -> picked.contains(stay.key())).toList();
  }

  /** 저장한 후보 중 가장 오래된 요금 조회 시각. 캐시에서 꺼낸 요금이 섞이면 그 시각이 된다. */
  private static Instant oldestFetch(
      RankedResults ranked,
      List<SearchResDTO.Option> options,
      List<BudgetAlternative> alternatives,
      Instant fallback) {
    Instant oldest = null;
    for (RankedFlight flight : ranked.allFlights()) {
      oldest = earlier(oldest, flight.candidate().offer().fetchedAt());
      for (List<RankedStay> group : List.of(flight.stays(), flight.moreStays())) {
        for (RankedStay stay : group) {
          oldest = earlier(oldest, stay.candidate().offer().fetchedAt());
        }
      }
    }
    for (StayCandidate stay : pickedTasteStays(ranked, options)) {
      oldest = earlier(oldest, stay.offer().fetchedAt());
    }
    for (BudgetAlternative alternative : alternatives) {
      oldest = earlier(oldest, alternative.flight().offer().fetchedAt());
      oldest = earlier(oldest, alternative.stay().offer().fetchedAt());
    }
    return oldest == null ? fallback : oldest;
  }

  /** 둘 중 null이 아닌 더 이른 시각. 둘 다 null이면 null이다. */
  private static Instant earlier(Instant a, Instant b) {
    return a == null ? b : b == null ? a : a.isBefore(b) ? a : b;
  }

  // ---- 후보 → 엔티티 ----

  /**
   * 항공사 칸에는 판매 항공사가 아니라 화면에 보여 줄 항공사({@link FlightOffer#displayCarrier()}: 운항 → 편명 → 판매 항공사)를 넣는다.
   * 예를 들어 Hahn Air가 파는 제주항공 편은 제주항공으로 저장한다.
   */
  private static SearchFlightOffer toFlightOffer(
      Long versionId, FlightCandidate candidate, SearchCriteria criteria, Instant fetchedAt) {
    FlightOffer offer = candidate.offer();
    List<FlightSlice> slices = offer.slices();
    Carrier carrier = offer.displayCarrier();
    String airlineCode = hasText(carrier.code()) ? carrier.code() : null;
    String knownName = AirlineNames.of(carrier);
    String airlineName =
        hasText(knownName) ? knownName : (airlineCode == null ? "알 수 없음" : airlineCode);
    SearchFlightOffer entity =
        new SearchFlightOffer(
            versionId,
            candidate.key(),
            offer.source(),
            offer.offerId(),
            airlineCode != null && airlineCode.length() <= 3 ? airlineCode : null,
            truncate(airlineName, 100),
            CABIN_ECONOMY,
            criteria.adults(),
            offer.price().amount(),
            offer.price().currency(),
            candidate.priceKrw().amount(),
            toLeg(slices.getFirst()),
            slices.size() > 1 ? toLeg(slices.get(1)) : null,
            offer.expiresAt(),
            earlier(offer.fetchedAt(), fetchedAt));
    entity.recordCheckedBags(offer.checkedBags());
    return entity;
  }

  private static SearchFlightOffer.Leg toLeg(FlightSlice slice) {
    return new SearchFlightOffer.Leg(
        slice.originAirport(),
        slice.destinationAirport(),
        slice.departingAt(),
        slice.arrivingAt(),
        slice.duration() == null ? null : Math.toIntExact(slice.duration().toMinutes()),
        slice.stops(),
        truncate(
            String.join(",", slice.segments().stream().map(FlightSegment::flightNumber).toList()),
            100));
  }

  private static SearchStayOffer toStayOffer(
      Long versionId, StayCandidate candidate, StayDates dates, Instant fetchedAt) {
    StayOffer offer = candidate.offer();
    SearchStayOffer entity =
        new SearchStayOffer(
            versionId,
            candidate.key(),
            offer.source(),
            truncate(offer.hotelId(), 64),
            offer.offerId(),
            truncate(offer.name(), 200),
            offer.stars(),
            offer.reviewScore() == null
                ? null
                : BigDecimal.valueOf(offer.reviewScore()).setScale(1, RoundingMode.HALF_UP),
            offer.reviewCount(),
            truncate(offer.address(), 300),
            offer.latitude(),
            offer.longitude(),
            truncate(offer.roomName(), 200),
            truncate(offer.boardType(), 16),
            truncate(offer.boardName(), 100),
            offer.refundable(),
            dates.nights(),
            offer.price().amount(),
            offer.price().currency(),
            candidate.priceKrw().amount(),
            earlier(offer.fetchedAt(), fetchedAt));
    // 주소를 자르면 깨진 링크가 되므로 칸보다 길면 버린다.
    String photoUrl =
        offer.photoUrl() == null || offer.photoUrl().length() > 500 ? null : offer.photoUrl();
    entity.recordDetails(photoUrl, offer.freeCancelUntil());
    entity.schedule(dates.checkin(), dates.checkout());
    return entity;
  }

  static String truncate(String value, int max) {
    if (value == null || value.length() <= max) {
      return value;
    }
    return value.substring(0, max - 1) + "…";
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }
}
