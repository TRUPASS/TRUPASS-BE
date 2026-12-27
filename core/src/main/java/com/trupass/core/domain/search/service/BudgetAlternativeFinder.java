package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.StayOffer;
import com.trupass.core.domain.search.entity.enums.AlternativeKind;
import com.trupass.core.domain.search.service.ResultRanker.RankedFlight;
import com.trupass.core.domain.search.service.ResultRanker.RankedResults;
import com.trupass.core.domain.search.service.ResultRanker.RankedStay;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 예산 안 조합이 없으면 날짜를 바꿔 다시 찾는다.
 *
 * <p>{@link #ROUNDS} 순서로 찾고, 한 차례에서 대안이 나오면 멈춘다. 모두 합쳐 {@link #TIME_LIMIT}까지만 찾는다. 실패하거나 시간이 지나면
 * 그때까지 찾은 것만 준다. 대안은 덤이라 검색을 실패시키지 않는다.
 *
 * <p>날짜 말고 다른 조건은 지킨다. 원하는 출발 시간대와 숙소 평점 하한에 맞는 조합만 대안으로 준다.
 */
@Component
public class BudgetAlternativeFinder implements DisposableBean {
  private static final Logger log = LoggerFactory.getLogger(BudgetAlternativeFinder.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  static final Duration TIME_LIMIT = Duration.ofSeconds(20);

  /** 다시 찾는 순서. 한 차례 안의 날짜는 동시에 찾는다. */
  static final List<List<AlternativeKind>> ROUNDS =
      List.of(
          List.of(AlternativeKind.DEPART_EARLIER, AlternativeKind.DEPART_LATER),
          List.of(AlternativeKind.ONE_NIGHT_LESS));

  private final ResultSearcher searcher;
  private final Clock clock;
  private final Duration timeLimit;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

  @Autowired
  public BudgetAlternativeFinder(ResultSearcher searcher, Clock clock) {
    this(searcher, clock, TIME_LIMIT);
  }

  BudgetAlternativeFinder(ResultSearcher searcher, Clock clock, Duration timeLimit) {
    this.searcher = searcher;
    this.clock = clock;
    this.timeLimit = timeLimit;
  }

  /** 뒤에서 찾기 시작한다. 돌려준 작업은 {@link #TIME_LIMIT} 안에 끝나고 예외를 던지지 않는다. 다시 찾을 필요가 없으면 바로 빈 목록이다. */
  CompletableFuture<List<BudgetAlternative>> start(SearchCriteria criteria, RankedResults ranked) {
    if (criteria.budgetKrw() == null || fitsBudget(ranked, criteria.budgetKrw())) {
      return CompletableFuture.completedFuture(List.of());
    }
    return CompletableFuture.supplyAsync(() -> find(criteria), executor)
        .exceptionally(e -> {
          log.warn("budget alternatives failed, continuing without them", e);
          return List.of();
        });
  }

  /** 결과에 예산 안 조합이 하나라도 있는지. 더보기도 본다. */
  static boolean fitsBudget(RankedResults ranked, long budgetKrw) {
    return ranked.allFlights().stream()
        .anyMatch(flight -> stays(flight).anyMatch(stay -> total(flight, stay) <= budgetKrw));
  }

  private List<BudgetAlternative> find(SearchCriteria criteria) {
    long deadline = System.nanoTime() + timeLimit.toNanos();
    for (List<AlternativeKind> round : ROUNDS) {
      Map<AlternativeKind, Future<Optional<BudgetAlternative>>> searches = new LinkedHashMap<>();
      for (AlternativeKind kind : round) {
        shifted(criteria, kind)
            .ifPresent(moved -> searches.put(kind, executor.submit(() -> search(kind, moved))));
      }
      List<BudgetAlternative> found = new ArrayList<>();
      searches.forEach((kind, search) -> await(kind, search, deadline).ifPresent(found::add));
      if (!found.isEmpty()) {
        return found.stream()
            .sorted(Comparator.comparingLong(BudgetAlternative::totalKrw))
            .toList();
      }
      if (System.nanoTime() >= deadline) {
        break;
      }
    }
    return List.of();
  }

  private Optional<BudgetAlternative> search(AlternativeKind kind, SearchCriteria moved) {
    return searcher.findOnOtherDates(moved, ranked -> pick(kind, moved, ranked));
  }

  private static Optional<BudgetAlternative> pick(
      AlternativeKind kind, SearchCriteria moved, RankedResults ranked) {
    return ranked.allFlights().stream()
        .filter(flight -> ResultRanker.inWindow(flight.candidate().offer(), moved))
        .flatMap(flight ->
            stays(flight)
                .filter(stay -> total(flight, stay) <= moved.budgetKrw())
                .filter(stay -> scoreMatches(stay.candidate().offer(), moved.minReviewScore()))
                .map(stay ->
                    new BudgetAlternative(
                        kind, flight.candidate(), stay.candidate(), stay.dates())))
        .findFirst();
  }

  /** 날짜를 바꾼 조건. 오늘이나 지난 날 떠나거나 숙박이 없어지면 비어 있다. */
  private Optional<SearchCriteria> shifted(SearchCriteria criteria, AlternativeKind kind) {
    int departureShift =
        switch (kind) {
          case DEPART_EARLIER -> -1;
          case DEPART_LATER -> 1;
          case ONE_NIGHT_LESS -> 0;
        };
    int returnShift = kind == AlternativeKind.ONE_NIGHT_LESS ? -1 : departureShift;
    LocalDate departure = criteria.departureDate().plusDays(departureShift);
    LocalDate returning = criteria.returnDate().plusDays(returnShift);
    if (!departure.isAfter(LocalDate.now(clock.withZone(SEOUL))) || !returning.isAfter(departure)) {
      return Optional.empty();
    }
    return Optional.of(criteria.withDates(departure, returning));
  }

  private static Optional<BudgetAlternative> await(
      AlternativeKind kind, Future<Optional<BudgetAlternative>> search, long deadline) {
    try {
      return search.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      search.cancel(true);
      log.info("budget alternative {} timed out", kind);
    } catch (ExecutionException e) {
      log.warn("budget alternative {} failed: {}", kind, Objects.toString(e.getCause()));
    } catch (InterruptedException e) {
      search.cancel(true);
      Thread.currentThread().interrupt();
    }
    return Optional.empty();
  }

  private static Stream<RankedStay> stays(RankedFlight flight) {
    return Stream.concat(flight.stays().stream(), flight.moreStays().stream());
  }

  private static long total(RankedFlight flight, RankedStay stay) {
    return Math.addExact(
        flight.candidate().priceKrw().amount(), stay.candidate().priceKrw().amount());
  }

  private static boolean scoreMatches(StayOffer stay, Double minReviewScore) {
    return minReviewScore == null
        || (stay.reviewScore() != null && stay.reviewScore() >= minReviewScore);
  }

  @Override
  public void destroy() {
    executor.shutdownNow();
  }
}
