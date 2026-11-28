package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightOffer;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightSegment;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightSlice;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.StayOffer;
import com.trupass.core.domain.search.dto.SearchResDTO;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchOption;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.ProgressStep;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchConditionRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.repository.SearchOptionRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.domain.search.service.CandidateSelector.Candidates;
import com.trupass.core.domain.search.service.CandidateSelector.FlightCandidate;
import com.trupass.core.domain.search.service.CandidateSelector.StayCandidate;
import com.trupass.core.global.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

  private final SearchVersionRepository versionRepository;
  private final SearchConditionRepository conditionRepository;
  private final SearchFlightOfferRepository flightOfferRepository;
  private final SearchStayOfferRepository stayOfferRepository;
  private final SearchOptionRepository optionRepository;
  private final SearchCombinationRepository combinationRepository;
  private final Clock clock;

  public SearchStepWriter(
      SearchVersionRepository versionRepository,
      SearchConditionRepository conditionRepository,
      SearchFlightOfferRepository flightOfferRepository,
      SearchStayOfferRepository stayOfferRepository,
      SearchOptionRepository optionRepository,
      SearchCombinationRepository combinationRepository,
      Clock clock) {
    this.versionRepository = versionRepository;
    this.conditionRepository = conditionRepository;
    this.flightOfferRepository = flightOfferRepository;
    this.stayOfferRepository = stayOfferRepository;
    this.optionRepository = optionRepository;
    this.combinationRepository = combinationRepository;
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
    conditionRepository.saveAll(SearchConditionBuilder.build(versionId, criteria));
    version.moveTo(ProgressStep.FLIGHT);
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
   * 후보, 추천 조합, 기본 선택 조합(1순위)을 저장하고 검색을 끝낸다.
   *
   * <p>{@code options}는 {@link TripRecommendationService#toOptions}가 후보 key로 다시 찾아 만든 것이라 key가 모두
   * 후보에 있다. 기본 조합 금액은 저장한 후보 금액으로 {@link SearchCombination}이 다시 계산한다(돈 코드, 리뷰어 2명).
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean complete(
      Long versionId,
      SearchCriteria criteria,
      Candidates candidates,
      List<SearchResDTO.Option> options,
      String summary,
      Instant priceCheckedAt) {
    SearchVersion version = lockInProgress(versionId);
    if (version == null) {
      return false;
    }
    Instant now = clock.instant();

    Map<String, SearchFlightOffer> flights = new HashMap<>();
    for (FlightCandidate candidate : candidates.flights()) {
      SearchFlightOffer saved =
          flightOfferRepository.save(toFlightOffer(versionId, candidate, criteria, priceCheckedAt));
      flights.put(candidate.key(), saved);
    }
    Map<String, SearchStayOffer> stays = new HashMap<>();
    for (StayCandidate candidate : candidates.stays()) {
      SearchStayOffer saved =
          stayOfferRepository.save(toStayOffer(versionId, candidate, criteria, priceCheckedAt));
      stays.put(candidate.key(), saved);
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

    SearchResDTO.Option best = options.getFirst();
    combinationRepository.save(
        new SearchCombination(
            versionId,
            flights.get(best.flight().key()),
            stays.get(best.stay().key()),
            Money.krw(0),
            now));

    version.addNotices(candidates.notes());
    version.complete(summary, priceCheckedAt, now);
    return true;
  }

  /** 검색을 실패로 끝낸다. 이미 끝났거나 취소됐으면 그대로 둔다. */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean fail(Long versionId, String failureCode, String failureReason) {
    SearchVersion version = lockInProgress(versionId);
    if (version == null) {
      return false;
    }
    version.fail(truncate(failureCode, 32), truncate(failureReason, 500), clock.instant());
    return true;
  }

  private SearchVersion lockInProgress(Long versionId) {
    return versionRepository
        .findByIdForUpdate(versionId)
        .filter(SearchVersion::isInProgress)
        .orElse(null);
  }

  // ---- 후보 → 엔티티 ----

  private static SearchFlightOffer toFlightOffer(
      Long versionId, FlightCandidate candidate, SearchCriteria criteria, Instant fetchedAt) {
    FlightOffer offer = candidate.offer();
    List<FlightSlice> slices = offer.slices();
    String ownerCode = offer.ownerCode();
    String airlineName =
        offer.ownerName() != null && !offer.ownerName().isBlank()
            ? offer.ownerName()
            : (ownerCode == null ? "알 수 없음" : ownerCode);
    SearchFlightOffer entity =
        new SearchFlightOffer(
            versionId,
            candidate.key(),
            offer.source(),
            offer.offerId(),
            ownerCode != null && ownerCode.length() <= 3 ? ownerCode : null,
            truncate(airlineName, 100),
            CABIN_ECONOMY,
            criteria.adults(),
            offer.price().amount(),
            offer.price().currency(),
            candidate.priceKrw().amount(),
            toLeg(slices.getFirst()),
            slices.size() > 1 ? toLeg(slices.get(1)) : null,
            offer.expiresAt(),
            fetchedAt);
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
      Long versionId, StayCandidate candidate, SearchCriteria criteria, Instant fetchedAt) {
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
            criteria.nights(),
            offer.price().amount(),
            offer.price().currency(),
            candidate.priceKrw().amount(),
            fetchedAt);
    // 주소를 자르면 깨진 링크가 되므로 칸보다 길면 버린다.
    String photoUrl =
        offer.photoUrl() == null || offer.photoUrl().length() > 500 ? null : offer.photoUrl();
    entity.recordDetails(photoUrl, offer.freeCancelUntil());
    return entity;
  }

  static String truncate(String value, int max) {
    if (value == null || value.length() <= max) {
      return value;
    }
    return value.substring(0, max - 1) + "…";
  }
}
