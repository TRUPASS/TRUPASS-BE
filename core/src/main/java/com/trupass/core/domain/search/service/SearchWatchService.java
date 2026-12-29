package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.entity.Search;
import com.trupass.core.domain.search.entity.SearchCombination;
import com.trupass.core.domain.search.entity.SearchFlightOffer;
import com.trupass.core.domain.search.entity.SearchFlightStay;
import com.trupass.core.domain.search.entity.SearchStayOffer;
import com.trupass.core.domain.search.entity.SearchVersion;
import com.trupass.core.domain.search.entity.enums.SearchOrigin;
import com.trupass.core.domain.search.entity.enums.SearchStatus;
import com.trupass.core.domain.search.exception.CombinationErrorCode;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchCombinationRepository;
import com.trupass.core.domain.search.repository.SearchFlightOfferRepository;
import com.trupass.core.domain.search.repository.SearchFlightStayRepository;
import com.trupass.core.domain.search.repository.SearchRepository;
import com.trupass.core.domain.search.repository.SearchStayOfferRepository;
import com.trupass.core.domain.search.repository.SearchVersionRepository;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 조건부 자동 결제가 쓰는 검색. 끝난 검색의 조건을 그대로 다시 검색하고, 결과에서 조건을 모두 지킨 목표가 이하의 조합을 고른다.
 *
 * <p>검색 결과 화면은 맞는 후보가 적으면 날짜를 넓히거나 조건을 풀어 보여 준다. 사용자가 보지 않고 결제하는 여기서는 풀어 준 후보를 고르지 않는다.
 */
@Service
public class SearchWatchService {
  /** 서버를 통틀어 동시에 다시 하는 검색 수. */
  public static final int MAX_RUNNING = 5;

  private final SearchVersionFinder finder;
  private final SearchRepository searchRepository;
  private final SearchVersionRepository versionRepository;
  private final SearchCombinationRepository combinationRepository;
  private final SearchFlightOfferRepository flightOfferRepository;
  private final SearchStayOfferRepository stayOfferRepository;
  private final SearchFlightStayRepository flightStayRepository;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  public SearchWatchService(
      SearchVersionFinder finder,
      SearchRepository searchRepository,
      SearchVersionRepository versionRepository,
      SearchCombinationRepository combinationRepository,
      SearchFlightOfferRepository flightOfferRepository,
      SearchStayOfferRepository stayOfferRepository,
      SearchFlightStayRepository flightStayRepository,
      ApplicationEventPublisher events,
      Clock clock) {
    this.finder = finder;
    this.searchRepository = searchRepository;
    this.versionRepository = versionRepository;
    this.combinationRepository = combinationRepository;
    this.flightOfferRepository = flightOfferRepository;
    this.stayOfferRepository = stayOfferRepository;
    this.flightStayRepository = flightStayRepository;
    this.events = events;
    this.clock = clock;
  }

  /**
   * 다시 검색할 여행.
   *
   * @param selectedAmount 그 검색에서 지금 고른 조합의 합계
   */
  public record Trip(
      String destination,
      LocalDate departureDate,
      LocalDate returnDate,
      int adults,
      Money selectedAmount) {}

  /**
   * 이번 검색에서 본 가격.
   *
   * @param lowest 조건을 지킨 조합의 가장 싼 합계. 그런 조합이 없으면 null
   * @param matched 목표가 이하의 조합을 골랐는가
   */
  public record Match(@Nullable Money lowest, boolean matched) {}

  /**
   * 다시 검색할 수 있는 내 검색인지 보고 여행을 돌려준다.
   *
   * @throws GeneralException 내 검색이 아니면 {@code SEARCH404_1}, 없는 버전이면 {@code SEARCH404_2}, 끝난 검색이 아니면
   *     {@code COMBINATION409_1}, 조건을 저장하기 전의 옛 검색이면 {@code SEARCH409_4}
   */
  @Transactional(readOnly = true)
  public Trip trip(Long userId, Long searchId, int versionNo) {
    SearchVersion version = finder.version(userId, searchId, versionNo).version();
    if (version.getStatus() != SearchStatus.COMPLETED) {
      throw new GeneralException(CombinationErrorCode.SEARCH_NOT_COMPLETED);
    }
    if (version.getFixedCriteria() == null) {
      throw new GeneralException(SearchErrorCode.CRITERIA_NOT_SAVED);
    }
    SearchCombination selected = combination(version);
    return new Trip(
        version.getDestinationText(),
        version.getDepartureDate(),
        version.getReturnDate(),
        version.getAdultCount(),
        new Money(selected.getTotalAmount(), selected.getCurrency()));
  }

  /**
   * 그 검색의 조건으로 새 검색을 시작한다. 하루 검색 횟수를 세지 않는다. 부르는 쪽 트랜잭션이 커밋되면 뒤에서 돈다.
   *
   * <p>자리를 세고 검색을 적는 동안 잠가, 서버 여러 대가 함께 불러도 {@value #MAX_RUNNING}건을 넘지 않는다.
   *
   * @param roundAt 이번 회차의 시각. 이보다 먼저 저장한 유료 공급사 가격은 다시 쓰지 않는다
   * @return 새 검색 번호. 버전은 언제나 1이다. 자리가 없으면 비어 있다
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Long> start(
      Long userId, Long searchId, int versionNo, Money target, Instant roundAt) {
    versionRepository.lockWatchStart();
    if (full()) {
      return Optional.empty();
    }
    SearchVersion base = finder.version(userId, searchId, versionNo).version();
    Instant now = clock.instant();
    Search search = searchRepository.save(new Search(userId, now));
    SearchVersion version =
        versionRepository.save(
            SearchVersion.watch(
                base,
                search.getId(),
                PendingInputJson.write(
                    FixedCriteria.within(
                        PendingInputJson.requirements(base.getFixedCriteria()), won(target))),
                now));
    events.publishEvent(new SearchStartedEvent(version.getId(), roundAt));
    return Optional.of(search.getId());
  }

  /** 자리가 없는가. 예약을 멈췄거나 회차를 포기했어도 아직 도는 검색은 자리를 차지한다. */
  private boolean full() {
    return versionRepository.countByOriginAndStatus(SearchOrigin.WATCH, SearchStatus.IN_PROGRESS)
        >= MAX_RUNNING;
  }

  /** 가격을 보지 못하고 끝나 곧 다시 해 볼 만한가. 실행기가 거절했거나 서버가 꺼져 끊긴 검색이다. */
  @Transactional(readOnly = true)
  public boolean retryable(Long searchId, int versionNo) {
    String code =
        versionRepository
            .findBySearchIdAndVersionNo(searchId, versionNo)
            .orElseThrow()
            .getFailureCode();
    return SearchErrorCode.SEARCH_BUSY.getCode().equals(code)
        || SearchErrorCode.SEARCH_INTERRUPTED.getCode().equals(code);
  }

  /**
   * 끝난 검색에서 날짜 · 출발 시간대 · 리뷰 점수를 모두 지킨 조합만 추려, 목표가 이하인 것 중 순위가 가장 높은 것을 고른다. 고른 조합은 그 검색의 선택으로 적는다.
   * 검색 결과를 적는 트랜잭션 안에서 부른다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Match choose(Long searchId, int versionNo, Money target) {
    SearchVersion version =
        versionRepository.findBySearchIdAndVersionNo(searchId, versionNo).orElseThrow();
    List<SearchFlightOffer> flights =
        flightOfferRepository
            .findBySearchVersionIdAndResultRankNotNullOrderByResultRankAsc(version.getId())
            .stream()
            .filter(flight -> keeps(version, flight))
            .toList();
    Map<Long, List<SearchFlightStay>> links =
        flightStayRepository
            .findBySearchVersionIdOrderByFlightOfferIdAscStayRankAsc(version.getId())
            .stream()
            .collect(Collectors.groupingBy(SearchFlightStay::getFlightOfferId));
    Map<Long, SearchStayOffer> stays =
        stayOfferRepository
            .findAllById(
                flights.stream()
                    .flatMap(flight -> links.getOrDefault(flight.getId(), List.of()).stream())
                    .map(SearchFlightStay::getStayOfferId)
                    .distinct()
                    .toList())
            .stream()
            .filter(stay -> keeps(version, stay))
            .collect(Collectors.toMap(SearchStayOffer::getId, Function.identity()));

    Money lowest = null;
    boolean matched = false;
    for (SearchFlightOffer flight : flights) {
      for (SearchFlightStay link : links.getOrDefault(flight.getId(), List.of())) {
        SearchStayOffer stay = stays.get(link.getStayOfferId());
        if (stay == null) {
          continue;
        }
        Money total = Money.krw(flight.getPriceKrw()).plus(Money.krw(stay.getPriceKrw()));
        if (lowest == null || total.amount() < lowest.amount()) {
          lowest = total;
        }
        if (!matched && total.amount() <= won(target)) {
          matched = true;
          combination(version).change(flight, stay, Money.krw(0), clock.instant());
        }
      }
    }
    return new Match(lowest, matched);
  }

  private SearchCombination combination(SearchVersion version) {
    return combinationRepository
        .findBySearchVersionId(version.getId())
        .orElseThrow(() -> new GeneralException(CombinationErrorCode.COMBINATION_NOT_FOUND));
  }

  private static boolean keeps(SearchVersion version, SearchFlightOffer flight) {
    SearchFlightOffer.Leg outbound = flight.getOutbound();
    SearchFlightOffer.Leg inbound = flight.getInbound();
    if (inbound == null
        || !outbound.departingAt().toLocalDate().equals(version.getDepartureDate())
        || !inbound.departingAt().toLocalDate().equals(version.getReturnDate())) {
      return false;
    }
    return version.getDepartTimeFrom() == null
        || version.getDepartTimeTo() == null
        || (!outbound.departingAt().toLocalTime().isBefore(version.getDepartTimeFrom())
            && !outbound.departingAt().toLocalTime().isAfter(version.getDepartTimeTo()));
  }

  private static boolean keeps(SearchVersion version, SearchStayOffer stay) {
    return version.getMinReviewScore() == null
        || (stay.getReviewScore() != null
            && stay.getReviewScore().compareTo(version.getMinReviewScore()) >= 0);
  }

  private static long won(Money target) {
    if (!Money.KRW.equals(target.currency())) {
      throw new IllegalArgumentException("target must be KRW: " + target.currency());
    }
    return target.amount();
  }
}
