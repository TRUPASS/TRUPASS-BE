package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightOffer;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.StayOffer;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.service.ResultRanker.FlightPick;
import com.trupass.core.domain.search.service.ResultRanker.RankedResults;
import com.trupass.core.domain.search.service.ResultRanker.StayDates;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.function.IntConsumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 결과 화면용 검색. 요청한 날짜로 항공·숙소를 동시에 찾고, 필요하면 날짜를 넓히거나 항공 일정에 맞춰 숙소를 더 찾은 뒤 {@link ResultRanker}로 순위를
 * 정한다.
 *
 * <ol>
 *   <li>요청한 날짜의 항공과 숙소를 가상 스레드로 동시에 찾는다.
 *   <li>요청을 지킨 항공(원하는 시간대 안)이 {@value ResultRanker#FLIGHT_RANKS}개보다 적으면 앞뒤 1일, 2일, 3일 순으로 넓혀 찾는다(박
 *       수는 그대로). 오늘이나 지난 날짜는 찾지 않는다.
 *   <li>항공 순위(추천 {@value ResultRanker#FLIGHT_RANKS}건과 더보기 후보)를 정하고, 그 일정 중 숙소를 아직 안 찾은 날짜가 있으면 그
 *       날짜로 숙소를 더 찾는다. 순위가 앞선 항공의 일정부터, 요청한 일정을 합쳐 {@value #MAX_STAY_DATES}개 일정까지만 찾는다.
 * </ol>
 *
 * <p>요청한 날짜의 검색이 실패하면 그 예외를 그대로 던진다. 넓힌 날짜·추가 숙소 검색은 실패해도 로그만 남기고 있는 결과로 진행한다.
 */
@Component
public class ResultSearcher {
  private static final Logger log = LoggerFactory.getLogger(ResultSearcher.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  /**
   * 숙소를 찾는 일정(체크인·체크아웃 쌍) 수 상한. 요청한 일정을 포함한다. 날짜를 앞뒤 3일까지 넓히면 일정이 7개까지 생기는데, 숙소 검색 한 번이 수 초 걸리고 공급사
   * 호출 수도 늘어서 순위가 낮은 일정은 찾지 않는다. 그 일정의 항공은 숙소가 없어 결과에서 빠진다.
   */
  static final int MAX_STAY_DATES = 6;

  /** {@link #findOnOtherDates}에서 숙소를 찾는 일정 수 상한. 밤 비행기처럼 도착일이 다른 항공까지 본다. */
  static final int MAX_OTHER_STAY_DATES = 2;

  private final FlightSearchClient flightSearchClient;
  private final StaySearchClient staySearchClient;
  private final ResultRanker ranker;
  private final Clock clock;

  public ResultSearcher(
      FlightSearchClient flightSearchClient,
      StaySearchClient staySearchClient,
      ResultRanker ranker,
      Clock clock) {
    this.flightSearchClient = flightSearchClient;
    this.staySearchClient = staySearchClient;
    this.ranker = ranker;
    this.clock = clock;
  }

  /**
   * @param ranked 항공 1순위부터. 비어 있지 않다.
   * @param flightOfferCount 받아 온 항공 운임 수(넓힌 날짜 포함).
   * @param stayOfferCount 받아 온 숙소 수(모든 일정 합).
   * @param searchedDayShift 항공을 앞뒤 며칠까지 넓혀 찾았는지. 넓히지 않았으면 0. 결과에 남은 항공의 날짜 차이({@link
   *     RankedResults#widenedDays()})와 다를 수 있다.
   */
  public record SearchedResults(
      RankedResults ranked, int flightOfferCount, int stayOfferCount, int searchedDayShift) {}

  /**
   * @param taste 숙소 취향. AI에게 넘길 취향 숙소를 고르는 데 쓴다.
   * @param freshSince 유료 공급사가 이보다 먼저 저장한 가격은 쓰지 않는다. {@code null}이면 공급사의 유효기간만 본다.
   * @param onFlightsDone 항공 검색(넓힌 날짜 포함)이 끝나면 받아 온 운임 수로 부른다. 진행 단계를 FLIGHT → STAY로 넘기는 데 쓴다. 예외를
   *     던지면(예: 사용자가 취소함) 숙소 검색을 취소하고 그 예외를 그대로 던진다.
   * @throws GeneralException 맞는 항공이 없으면 {@code NO_FLIGHT_FOUND}, 어느 항공 일정에도 숙소가 없으면 {@code
   *     NO_STAY_FOUND}.
   */
  SearchedResults search(
      SearchCriteria criteria,
      StayTaste taste,
      @Nullable Instant freshSince,
      Map<String, Long> timings,
      IntConsumer onFlightsDone) {
    StayDates requested = new StayDates(criteria.departureDate(), criteria.returnDate());
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<Timed<List<StayOffer>>> baseStays =
          executor.submit(timed(() -> searchStays(criteria, requested, true, freshSince)));

      List<FlightOffer> flights;
      List<FlightPick> picks;
      int searchedDayShift;
      try {
        Timed<List<FlightOffer>> base =
            await(
                executor.submit(
                    timed(() ->
                        searchFlights(
                            criteria,
                            criteria.departureDate(),
                            criteria.returnDate(),
                            true,
                            freshSince))));
        timings.put("flightSearch", base.millis());
        flights = new ArrayList<>(base.value());
        searchedDayShift = widen(criteria, flights, freshSince, executor, timings);

        onFlightsDone.accept(flights.size());
        if (flights.isEmpty()) {
          throw new GeneralException(SearchErrorCode.NO_FLIGHT_FOUND);
        }
        picks = ranker.rankFlights(flights, criteria);
        if (picks.isEmpty()) {
          throw new GeneralException(SearchErrorCode.NO_FLIGHT_FOUND);
        }
      } catch (RuntimeException e) {
        baseStays.cancel(true);
        throw e;
      }

      Timed<List<StayOffer>> base = await(baseStays);
      timings.put("staySearch", base.millis());
      Map<StayDates, List<StayOffer>> staysByDates = new LinkedHashMap<>();
      staysByDates.put(requested, base.value());
      searchMissingStays(criteria, picks, staysByDates, freshSince, executor, timings);

      RankedResults ranked = ranker.assemble(picks, staysByDates, criteria, taste);
      if (ranked.flights().isEmpty()) {
        throw new GeneralException(SearchErrorCode.NO_STAY_FOUND);
      }
      int stayOfferCount = staysByDates.values().stream().mapToInt(List::size).sum();
      return new SearchedResults(ranked, flights.size(), stayOfferCount, searchedDayShift);
    }
  }

  /**
   * 사용자가 말한 날짜가 아닌 날짜에서 조합 하나를 찾는다. 날짜를 더 넓히지 않고, 유료 공급사는 저장해 둔 결과만 쓴다.
   *
   * <p>도착일이 다른 항공이 섞이면 숙소 일정이 여럿이다. 순위가 앞선 항공의 일정부터 하나씩 숙소를 찾고, {@code pick}이 고르면 바로 멈춘다. 다음 일정을
   * 찾다가 실패하거나 시간이 지나 이미 찾은 조합을 잃지 않기 위해서다. 한 일정의 숙소 검색이 실패하면 그 일정만 건너뛴다.
   *
   * @param criteria 찾을 날짜를 넣은 조건.
   * @param pick 한 일정의 결과에서 조합을 고른다. 맞는 것이 없으면 비어 있다.
   */
  <T> Optional<T> findOnOtherDates(
      SearchCriteria criteria, Function<RankedResults, Optional<T>> pick) {
    List<FlightPick> picks =
        ranker.rankFlights(
            searchFlights(criteria, criteria.departureDate(), criteria.returnDate(), false, null),
            criteria);
    List<StayDates> stayDates =
        picks.stream().map(FlightPick::dates).distinct().limit(MAX_OTHER_STAY_DATES).toList();
    for (StayDates dates : stayDates) {
      List<StayOffer> stays;
      try {
        stays = searchStays(criteria, dates, false, null);
      } catch (RuntimeException e) {
        if (Thread.currentThread().isInterrupted()) {
          throw e;
        }
        log.warn("stay search {} (other dates) failed, skipping: {}", dates, e.toString());
        continue;
      }
      Optional<T> found =
          pick.apply(ranker.assemble(picks, Map.of(dates, stays), criteria, StayTaste.NONE));
      if (found.isPresent()) {
        return found;
      }
    }
    return Optional.empty();
  }

  /**
   * 요청을 지킨 항공이 모자라면 앞뒤로 하루씩 넓혀 가며 찾아 {@code flights}에 더한다. 같은 거리의 앞·뒤 날짜는 동시에 찾는다. 며칠까지 넓혔는지 돌려준다.
   */
  private int widen(
      SearchCriteria criteria,
      List<FlightOffer> flights,
      @Nullable Instant freshSince,
      ExecutorService executor,
      Map<String, Long> timings) {
    if (ranker.matchingFlightCount(flights, criteria) >= ResultRanker.FLIGHT_RANKS) {
      return 0;
    }
    long started = System.nanoTime();
    int searched = 0;
    LocalDate today = LocalDate.now(clock.withZone(SEOUL));
    for (int days = 1;
        days <= ResultRanker.MAX_DAY_SHIFT
            && ranker.matchingFlightCount(flights, criteria) < ResultRanker.FLIGHT_RANKS;
        days++) {
      List<Future<List<FlightOffer>>> round = new ArrayList<>();
      for (int shift : new int[] {-days, days}) {
        LocalDate departure = criteria.departureDate().plusDays(shift);
        if (!departure.isAfter(today)) {
          continue;
        }
        LocalDate returning = criteria.returnDate().plusDays(shift);
        round.add(
            executor.submit(
                () -> searchFlights(criteria, departure, returning, false, freshSince)));
        searched = days;
      }
      for (Future<List<FlightOffer>> future : round) {
        flights.addAll(bestEffort(future, "flight search (widened dates)"));
      }
    }
    timings.put("widenSearch", millisSince(started));
    return searched;
  }

  /**
   * 항공 후보 일정 중 숙소를 아직 안 찾은 날짜를 동시에 찾아 {@code staysByDates}에 넣는다. 순위가 앞선 항공의 일정부터 {@value
   * #MAX_STAY_DATES}개 일정까지만 찾는다.
   */
  private void searchMissingStays(
      SearchCriteria criteria,
      List<FlightPick> picks,
      Map<StayDates, List<StayOffer>> staysByDates,
      @Nullable Instant freshSince,
      ExecutorService executor,
      Map<String, Long> timings) {
    List<StayDates> wanted =
        picks.stream()
            .map(FlightPick::dates)
            .distinct()
            .filter(dates -> !staysByDates.containsKey(dates))
            .toList();
    List<StayDates> missing =
        wanted.subList(0, Math.min(wanted.size(), MAX_STAY_DATES - staysByDates.size()));
    if (missing.size() < wanted.size()) {
      log.info(
          "skipping stay search for {} lower-ranked date pairs: {}",
          wanted.size() - missing.size(),
          wanted.subList(missing.size(), wanted.size()));
    }
    if (missing.isEmpty()) {
      return;
    }
    long started = System.nanoTime();
    Map<StayDates, Future<List<StayOffer>>> futures = new LinkedHashMap<>();
    for (StayDates dates : missing) {
      futures.put(dates, executor.submit(() -> searchStays(criteria, dates, false, freshSince)));
    }
    futures.forEach(
        (dates, future) -> staysByDates.put(dates, bestEffort(future, "stay search " + dates)));
    timings.put("extraStaySearch", millisSince(started));
  }

  /**
   * 출발 시간대는 Duffel에 넘기지 않는다. 넘기면 그 시간대에 편이 없을 때 다시 불러야 해서, 넓게 받아 온 뒤 {@link ResultRanker}가 순위로 가린다.
   */
  private List<FlightOffer> searchFlights(
      SearchCriteria criteria,
      LocalDate departure,
      LocalDate returning,
      boolean requestedDates,
      @Nullable Instant freshSince) {
    return flightSearchClient.search(
        new SearchClientReqDTO.Flight(
            criteria.origin().code(),
            criteria.destination().code(),
            departure,
            returning,
            criteria.adults(),
            null,
            null,
            TripRecommendationService.MAX_CONNECTIONS,
            requestedDates,
            freshSince));
  }

  private List<StayOffer> searchStays(
      SearchCriteria criteria,
      StayDates dates,
      boolean requestedDates,
      @Nullable Instant freshSince) {
    return staySearchClient.search(
        new SearchClientReqDTO.Stay(
            criteria.destination().nameEn(),
            criteria.destination().countryCode(),
            dates.checkin(),
            dates.checkout(),
            criteria.adults(),
            criteria.minReviewScore(),
            TripRecommendationService.STAY_LIMIT,
            requestedDates,
            freshSince));
  }

  // ---- 기다리기 ----

  private record Timed<T>(T value, long millis) {}

  private static <T> Callable<Timed<T>> timed(Callable<T> call) {
    return () -> {
      long started = System.nanoTime();
      T value = call.call();
      return new Timed<>(value, millisSince(started));
    };
  }

  /** 결과를 기다린다. 작업이 던진 예외는 그대로 던진다. */
  private static <T> T await(Future<T> future) {
    try {
      return future.get();
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException(cause);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("search interrupted", e);
    }
  }

  /** 결과를 기다리되, 실패하면 로그만 남기고 빈 목록으로 본다. */
  private static <T> List<T> bestEffort(Future<List<T>> future, String what) {
    try {
      return await(future);
    } catch (RuntimeException e) {
      if (Thread.currentThread().isInterrupted()) {
        throw e;
      }
      log.warn("{} failed, continuing without it: {}", what, e.toString());
      return List.of();
    }
  }

  private static long millisSince(long startedNanos) {
    return (System.nanoTime() - startedNanos) / 1_000_000;
  }
}
