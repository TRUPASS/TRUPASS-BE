package com.trupass.core.domain.search.service;

import static com.trupass.core.domain.search.service.SearchFixtures.DEPARTURE;
import static com.trupass.core.domain.search.service.SearchFixtures.RETURN;
import static com.trupass.core.domain.search.service.SearchFixtures.criteria;
import static com.trupass.core.domain.search.service.SearchFixtures.slice;
import static com.trupass.core.domain.search.service.SearchFixtures.stay;
import static com.trupass.core.domain.search.service.SearchFixtures.usd1400;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightOffer;
import com.trupass.core.domain.search.entity.enums.AlternativeKind;
import com.trupass.core.domain.search.service.ResultRanker.RankedResults;
import com.trupass.core.domain.search.service.ResultRanker.StayDates;
import com.trupass.core.global.common.Money;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** 숙소는 언제나 30만 원, 항공은 출발일과 귀국일마다 정한 값이다(합성 데이터). */
class BudgetAlternativeFinderTest {
  private static final long BUDGET = 1_000_000L;
  private static final StayDates REQUESTED = new StayDates(DEPARTURE, RETURN);
  private static final StayDates EARLIER =
      new StayDates(DEPARTURE.minusDays(1), RETURN.minusDays(1));
  private static final StayDates LATER = new StayDates(DEPARTURE.plusDays(1), RETURN.plusDays(1));
  private static final StayDates SHORTER = new StayDates(DEPARTURE, RETURN.minusDays(1));

  /** 하루 늦게 밤 비행기로 떠나 다음 날 도착하는 일정. */
  private static final StayDates OVERNIGHT = new StayDates(DEPARTURE.plusDays(2), LATER.checkout());

  /** 하루 늦은 날의 밤 비행기 가격. null이면 없다. */
  private Long overnightPrice;

  /** 이 날 체크인하는 숙소 검색은 실패한다. */
  private LocalDate failingCheckin;

  /** 무엇을 바꿀지 고르는 AI. 기본은 실패라 정해진 순서로 찾는다. */
  private BudgetAlternativeFinder.KindChooser chooser =
      possible -> {
        throw new IllegalStateException("agent down");
      };

  private final ResultRanker ranker = new ResultRanker(usd1400());
  private final List<SearchClientReqDTO.Flight> flightRequests = new CopyOnWriteArrayList<>();
  private final List<String> activities = new CopyOnWriteArrayList<>();
  private Consumer<String> activity = activities::add;
  private final List<SearchClientReqDTO.Stay> stayRequests = new CopyOnWriteArrayList<>();

  @Test
  void 예산을_말하지_않았거나_예산_안_조합이_있으면_다시_찾지_않는다() {
    assertThat(find(criteria(), 900_000, Map.of(LATER, 100_000L))).isEmpty();
    assertThat(find(budget(), 700_000, Map.of(LATER, 100_000L))).isEmpty();

    assertThat(flightRequests).isEmpty();
  }

  @Test
  void 하루_앞뒤에서_찾으면_싼_순서로_주고_박_수는_줄이지_않는다() {
    List<BudgetAlternative> found =
        find(budget(), 900_000, Map.of(EARLIER, 600_000L, LATER, 500_000L, SHORTER, 100_000L));

    assertThat(found)
        .extracting(BudgetAlternative::kind, BudgetAlternative::totalKrw, BudgetAlternative::dates)
        .containsExactly(
            tuple(AlternativeKind.DEPART_LATER, 800_000L, LATER),
            tuple(AlternativeKind.DEPART_EARLIER, 900_000L, EARLIER));
    // 유료 공급사는 저장해 둔 결과만 쓰도록 요청한 날짜가 아니라고 알린다
    assertThat(flightRequests).hasSize(2).noneMatch(SearchClientReqDTO.Flight::requestedDates);
    assertThat(stayRequests).hasSize(2).noneMatch(SearchClientReqDTO.Stay::requestedDates);
  }

  @Test
  void 하루_앞뒤도_예산을_넘으면_1박을_줄여_찾는다() {
    assertThat(find(budget(), 900_000, Map.of(LATER, 800_000L, SHORTER, 700_000L)))
        .extracting(BudgetAlternative::kind, BudgetAlternative::totalKrw)
        .containsExactly(tuple(AlternativeKind.ONE_NIGHT_LESS, BUDGET));
  }

  @Test
  void 고른_순서로_찾고_고르지_않은_날짜는_찾지_않는다() {
    chooser = possible -> List.of(AlternativeKind.ONE_NIGHT_LESS, AlternativeKind.DEPART_LATER);
    Map<StayDates, Long> prices = Map.of(EARLIER, 100_000L, LATER, 100_000L, SHORTER, 600_000L);

    assertThat(find(budget(), 900_000, prices))
        .extracting(BudgetAlternative::kind)
        .containsExactly(AlternativeKind.ONE_NIGHT_LESS);
    assertThat(flightRequests).hasSize(1);

    // 첫 차례에 없으면 다음 차례로 넘어간다. 하루 일찍은 고르지 않아 찾지 않는다
    assertThat(find(budget(), 900_000, Map.of(EARLIER, 100_000L, LATER, 100_000L)))
        .extracting(BudgetAlternative::kind)
        .containsExactly(AlternativeKind.DEPART_LATER);
  }

  @Test
  void 바꿔도_되는_것이_없으면_찾지_않는다() {
    chooser = possible -> List.of();

    assertThat(find(budget(), 900_000, Map.of(LATER, 100_000L))).isEmpty();
    assertThat(flightRequests).isEmpty();
  }

  @Test
  void 제때_고르지_못하면_정해진_순서로_찾는다() {
    chooser =
        possible -> {
          sleepLong();
          return List.of();
        };

    assertThat(find(budget(), 900_000, Map.of(LATER, 500_000L)))
        .extracting(BudgetAlternative::kind)
        .containsExactly(AlternativeKind.DEPART_LATER);
  }

  @Test
  void 가능한_것만_바꾼_날짜와_함께_넘긴다() {
    Map<AlternativeKind, LocalDate> departures = new ConcurrentHashMap<>();
    chooser =
        possible -> {
          possible.forEach((kind, moved) -> departures.put(kind, moved.departureDate()));
          return List.of(AlternativeKind.DEPART_EARLIER);
        };

    // 내일 떠나는 일정이라 하루 일찍은 가능하지 않다. 골라도 찾지 않는다
    assertThat(
            find(
                budget(),
                900_000,
                Map.of(EARLIER, 100_000L),
                DEPARTURE.minusDays(1),
                Duration.ofSeconds(5)))
        .isEmpty();
    assertThat(departures)
        .containsOnly(
            Map.entry(AlternativeKind.DEPART_LATER, DEPARTURE.plusDays(1)),
            Map.entry(AlternativeKind.ONE_NIGHT_LESS, DEPARTURE));
    assertThat(flightRequests).isEmpty();
  }

  @Test
  void 하는_일을_차례로_알린다() {
    find(budget(), 900_000, Map.of(SHORTER, 600_000L));

    assertThat(activities)
        .containsExactly(
            "예산 안 조합이 없어 날짜를 바꿔도 되는지 확인하는 중입니다.",
            "하루 일찍 떠나는 일정과 하루 늦게 떠나는 일정을 찾는 중입니다.",
            "1박 줄인 일정을 찾는 중입니다.",
            "날짜를 바꿔 예산 안 조합 1개를 찾았습니다.");

    activities.clear();
    chooser = possible -> List.of(AlternativeKind.ONE_NIGHT_LESS);
    find(budget(), 900_000, Map.of());
    assertThat(activities).last().isEqualTo("날짜를 바꿔도 예산 안 조합을 찾지 못했습니다.");

    activities.clear();
    chooser = possible -> List.of();
    find(budget(), 900_000, Map.of());
    assertThat(activities).last().isEqualTo("바꿔도 되는 날짜가 없어 요청한 날짜의 조합만 보여 드립니다.");

    activities.clear();
    find(budget(), 100_000, Map.of());
    assertThat(activities).isEmpty();
  }

  @Test
  void 오늘_떠나는_날짜와_숙박이_없는_일정은_찾지_않는다() {
    SearchCriteria oneNight = budget().withDates(DEPARTURE, DEPARTURE.plusDays(1));

    assertThat(find(oneNight, 900_000, Map.of(), DEPARTURE.minusDays(1), Duration.ofSeconds(5)))
        .isEmpty();

    assertThat(flightRequests)
        .extracting(SearchClientReqDTO.Flight::departureDate)
        .containsExactly(DEPARTURE.plusDays(1));
  }

  @Test
  void 원하는_출발_시간대와_평점_하한을_지킨_조합만_준다() {
    // 항공은 09:00 출발, 숙소는 평점 8.5다
    Map<StayDates, Long> prices = Map.of(LATER, 100_000L);
    assertThat(
            find(criteria(BUDGET, 8.0, LocalTime.of(6, 0), LocalTime.of(12, 0)), 900_000, prices))
        .hasSize(1);
    assertThat(
            find(criteria(BUDGET, null, LocalTime.of(18, 0), LocalTime.of(23, 0)), 900_000, prices))
        .isEmpty();
    assertThat(find(criteria(BUDGET, 9.0, null, null), 900_000, prices)).isEmpty();
  }

  @Test
  void 한쪽_날짜가_실패해도_찾은_대안은_준다() {
    // 가격을 -1로 두면 그 날짜 검색이 실패한다
    assertThat(find(budget(), 900_000, Map.of(EARLIER, -1L, LATER, 500_000L)))
        .extracting(BudgetAlternative::kind)
        .containsExactly(AlternativeKind.DEPART_LATER);
  }

  @Test
  void 시간이_지나면_그때까지_찾은_것만_준다() {
    // 가격을 0으로 두면 그 날짜 검색이 끝나지 않는다
    long started = System.nanoTime();
    List<BudgetAlternative> found =
        find(
            budget(),
            900_000,
            Map.of(EARLIER, 500_000L, LATER, 0L),
            DEPARTURE.minusDays(20),
            Duration.ofSeconds(1));

    assertThat(found)
        .extracting(BudgetAlternative::kind)
        .containsExactly(AlternativeKind.DEPART_EARLIER);
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
  }

  @Test
  void 하는_일을_알리는_것이_늦어져도_제한_시간_안에_찾은_것을_준다() {
    activity = text -> sleepLong();

    long started = System.nanoTime();
    List<BudgetAlternative> found =
        find(
            budget(),
            900_000,
            Map.of(LATER, 500_000L),
            DEPARTURE.minusDays(20),
            Duration.ofSeconds(1));

    assertThat(found)
        .extracting(BudgetAlternative::kind)
        .containsExactly(AlternativeKind.DEPART_LATER);
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
  }

  @Test
  void 앞_일정에서_찾으면_다음_일정의_숙소는_조회하지_않는다() {
    overnightPrice = 600_000L;
    failingCheckin = OVERNIGHT.checkin();

    assertThat(find(budget(), 900_000, Map.of(LATER, 500_000L)))
        .extracting(BudgetAlternative::dates)
        .containsExactly(LATER);
    assertThat(stayRequests)
        .extracting(SearchClientReqDTO.Stay::checkin)
        .containsExactly(LATER.checkin());
  }

  @Test
  void 한_일정의_숙소_검색이_실패하면_다음_일정에서_찾는다() {
    overnightPrice = 600_000L;
    failingCheckin = LATER.checkin();

    assertThat(find(budget(), 900_000, Map.of(LATER, 500_000L)))
        .extracting(BudgetAlternative::dates, BudgetAlternative::totalKrw)
        .containsExactly(tuple(OVERNIGHT, 900_000L));
  }

  private static SearchCriteria budget() {
    return criteria(BUDGET, null, null, null);
  }

  private List<BudgetAlternative> find(
      SearchCriteria criteria, long requestedPrice, Map<StayDates, Long> prices) {
    return find(criteria, requestedPrice, prices, DEPARTURE.minusDays(20), Duration.ofSeconds(5));
  }

  private List<BudgetAlternative> find(
      SearchCriteria criteria,
      long requestedPrice,
      Map<StayDates, Long> prices,
      LocalDate today,
      Duration timeLimit) {
    FlightSearchClient flights =
        request -> {
          flightRequests.add(request);
          Long price = prices.get(new StayDates(request.departureDate(), request.returnDate()));
          if (price == null) {
            return List.of();
          }
          if (price < 0) {
            throw new IllegalStateException("supplier down");
          }
          if (price == 0) {
            sleepLong();
          }
          FlightOffer daytime = flight(request.departureDate(), request.returnDate(), price);
          return overnightPrice == null
              ? List.of(daytime)
              : List.of(
                  daytime,
                  flight(request.departureDate(), request.returnDate(), overnightPrice, 23));
        };
    StaySearchClient stays =
        request -> {
          stayRequests.add(request);
          if (request.checkin().equals(failingCheckin)) {
            throw new IllegalStateException("supplier down");
          }
          return List.of(stay("h1", 300_000L, 8.5, 100));
        };
    ZoneId seoul = ZoneId.of("Asia/Seoul");
    Clock clock = Clock.fixed(today.atTime(12, 0).atZone(seoul).toInstant(), seoul);
    RankedResults ranked =
        ranker.assemble(
            ranker.rankFlights(List.of(flight(DEPARTURE, RETURN, requestedPrice)), criteria),
            Map.of(REQUESTED, List.of(stay("h1", 300_000L, 8.5, 100))),
            criteria,
            StayTaste.NONE);
    BudgetAlternativeFinder finder =
        new BudgetAlternativeFinder(
            new ResultSearcher(flights, stays, ranker, clock),
            clock,
            timeLimit,
            Duration.ofMillis(300));
    try {
      return finder.start(criteria, ranked, chooser, activity).join();
    } finally {
      finder.destroy();
    }
  }

  private static void sleepLong() {
    try {
      Thread.sleep(Duration.ofMinutes(1));
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static FlightOffer flight(LocalDate departure, LocalDate returning, long krw) {
    return flight(departure, returning, krw, 9);
  }

  private static FlightOffer flight(
      LocalDate departure, LocalDate returning, long krw, int departureHour) {
    return new FlightOffer(
        "DUFFEL_TEST",
        "off_LJ_" + departure + returning + departureHour,
        "LJ",
        "LJ Airways",
        Money.krw(krw),
        null,
        List.of(
            slice(
                "GMP", "KIX", "LJ201", departure.atTime(departureHour, 0), Duration.ofMinutes(110)),
            slice("KIX", "GMP", "LJ202", returning.atTime(10, 0), Duration.ofMinutes(115))),
        null);
  }
}
