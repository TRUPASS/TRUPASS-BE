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
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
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
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 예산 안 조합이 없으면 날짜를 바꿔 다시 찾는다.
 *
 * <p>무엇을 어떤 순서로 바꿀지는 {@link KindChooser}(AI)가 고른다. {@link #CHOICE_LIMIT} 안에 고르지 못하면 {@link
 * AlternativeKind}에 적힌 순서로 모두 찾는다. 이어지는 하루 앞뒤는 한 차례에 동시에 찾고, 한 차례에서 대안이 나오면 멈춘다.
 *
 * <p>고르는 시간까지 모두 합쳐 {@link #TIME_LIMIT}까지만 찾는다. 실패하거나 시간이 지나면 그때까지 찾은 것만 준다. 대안은 덤이라 검색을 실패시키지 않는다.
 *
 * <p>날짜 말고 다른 조건은 지킨다. 원하는 출발 시간대와 숙소 평점 하한에 맞는 조합만 대안으로 준다.
 */
@Component
public class BudgetAlternativeFinder implements DisposableBean {
  private static final Logger log = LoggerFactory.getLogger(BudgetAlternativeFinder.class);
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  static final Duration TIME_LIMIT = Duration.ofSeconds(20);

  /** 무엇을 바꿀지 고르기를 기다리는 시간. agent의 ACTION_LLM_TIMEOUT_SECONDS(5초)보다 길어야 한다. */
  static final Duration CHOICE_LIMIT = Duration.ofSeconds(6);

  /** 바꿔도 되는 것을 먼저 해 볼 순서로 고른다. 바꿀 수 없으면 빈 목록이고, 고르지 못하면 예외를 던진다. */
  @FunctionalInterface
  interface KindChooser {
    /** {@code possible}은 고를 수 있는 것과 그렇게 바꾼 조건이다. */
    List<AlternativeKind> choose(Map<AlternativeKind, SearchCriteria> possible);
  }

  private final ResultSearcher searcher;
  private final Clock clock;
  private final Duration timeLimit;
  private final Duration choiceLimit;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

  @Autowired
  public BudgetAlternativeFinder(ResultSearcher searcher, Clock clock) {
    this(searcher, clock, TIME_LIMIT, CHOICE_LIMIT);
  }

  BudgetAlternativeFinder(
      ResultSearcher searcher, Clock clock, Duration timeLimit, Duration choiceLimit) {
    this.searcher = searcher;
    this.clock = clock;
    this.timeLimit = timeLimit;
    this.choiceLimit = choiceLimit;
  }

  /**
   * 뒤에서 찾기 시작한다. 돌려준 작업은 {@link #TIME_LIMIT} 안에 끝나고 예외를 던지지 않는다. 다시 찾을 필요가 없으면 바로 빈 목록이다. {@code
   * activity}에는 지금 하는 일을 화면 문구로 차례로 알린다. 알리는 일이 늦어져도 제한 시간까지만 기다린다.
   */
  CompletableFuture<List<BudgetAlternative>> start(
      SearchCriteria criteria,
      RankedResults ranked,
      KindChooser chooser,
      Consumer<String> activity) {
    if (criteria.budgetKrw() == null || fitsBudget(ranked, criteria.budgetKrw())) {
      return CompletableFuture.completedFuture(List.of());
    }
    return CompletableFuture.supplyAsync(
            () -> {
              long deadline = System.nanoTime() + timeLimit.toNanos();
              Activities activities = new Activities(activity);
              List<BudgetAlternative> found = find(criteria, chooser, activities, deadline);
              activities.await(deadline);
              return found;
            },
            executor)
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

  private List<BudgetAlternative> find(
      SearchCriteria criteria, KindChooser chooser, Activities activities, long deadline) {
    Map<AlternativeKind, SearchCriteria> possible = new EnumMap<>(AlternativeKind.class);
    for (AlternativeKind kind : AlternativeKind.values()) {
      shifted(criteria, kind).ifPresent(moved -> possible.put(kind, moved));
    }
    if (possible.isEmpty()) {
      return List.of();
    }
    activities.add("예산 안 조합이 없어 날짜를 바꿔도 되는지 확인하는 중입니다.");
    List<AlternativeKind> chosen = choose(chooser, possible);
    if (chosen.isEmpty()) {
      activities.add("바꿔도 되는 날짜가 없어 요청한 날짜의 조합만 보여 드립니다.");
      return List.of();
    }
    for (List<AlternativeKind> round : rounds(chosen)) {
      activities.add(
          round.stream().map(AlternativeKind::getSchedule).collect(Collectors.joining("과 "))
              + "을 찾는 중입니다.");
      Map<AlternativeKind, Future<Optional<BudgetAlternative>>> searches = new LinkedHashMap<>();
      for (AlternativeKind kind : round) {
        searches.put(kind, executor.submit(() -> search(kind, possible.get(kind))));
      }
      List<BudgetAlternative> found = new ArrayList<>();
      searches.forEach((kind, search) -> await(kind, search, deadline).ifPresent(found::add));
      if (!found.isEmpty()) {
        activities.add("날짜를 바꿔 예산 안 조합 " + found.size() + "개를 찾았습니다.");
        return found.stream()
            .sorted(Comparator.comparingLong(BudgetAlternative::totalKrw))
            .toList();
      }
      if (System.nanoTime() >= deadline) {
        break;
      }
    }
    activities.add("날짜를 바꿔도 예산 안 조합을 찾지 못했습니다.");
    return List.of();
  }

  /** 고르지 못하면 가능한 것을 모두 정해진 순서로 찾는다. */
  private List<AlternativeKind> choose(
      KindChooser chooser, Map<AlternativeKind, SearchCriteria> possible) {
    Future<List<AlternativeKind>> choosing =
        executor.submit(() -> chooser.choose(Collections.unmodifiableMap(possible)));
    try {
      List<AlternativeKind> chosen =
          choosing.get(choiceLimit.toNanos(), TimeUnit.NANOSECONDS).stream()
              .filter(possible::containsKey)
              .distinct()
              .toList();
      log.info("budget alternative kinds chosen: {} of {}", chosen, possible.keySet());
      return chosen;
    } catch (TimeoutException e) {
      choosing.cancel(true);
      log.warn("budget alternative kinds not chosen in time, trying all");
    } catch (ExecutionException e) {
      log.warn(
          "budget alternative kinds not chosen, trying all: {}", Objects.toString(e.getCause()));
    } catch (InterruptedException e) {
      choosing.cancel(true);
      Thread.currentThread().interrupt();
    }
    return List.copyOf(possible.keySet());
  }

  /** 이어지는 하루 앞뒤는 한 차례로 묶어 동시에 찾는다. */
  private static List<List<AlternativeKind>> rounds(List<AlternativeKind> kinds) {
    List<List<AlternativeKind>> rounds = new ArrayList<>();
    for (AlternativeKind kind : kinds) {
      boolean joins =
          !rounds.isEmpty()
              && kind != AlternativeKind.ONE_NIGHT_LESS
              && !rounds.getLast().contains(AlternativeKind.ONE_NIGHT_LESS);
      if (!joins) {
        rounds.add(new ArrayList<>());
      }
      rounds.getLast().add(kind);
    }
    return rounds;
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

  /** 하는 일을 뒤에서 하나씩 차례로 알린다. 저장이 늦어져도 찾는 일은 멈추지 않는다. */
  private final class Activities {
    private final Consumer<String> activity;
    private CompletableFuture<Void> last = CompletableFuture.completedFuture(null);

    private Activities(Consumer<String> activity) {
      this.activity = activity;
    }

    private void add(String text) {
      last = last.exceptionally(e -> null).thenRunAsync(() -> activity.accept(text), executor);
    }

    /** 남은 문구를 {@code deadline}까지만 기다린다. */
    private void await(long deadline) {
      try {
        last.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
      } catch (TimeoutException e) {
        log.warn("budget alternative activities not recorded in time");
      } catch (ExecutionException e) {
        log.warn("budget alternative activity failed: {}", Objects.toString(e.getCause()));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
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
