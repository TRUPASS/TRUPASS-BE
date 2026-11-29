package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightOffer;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightSlice;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.StayOffer;
import com.trupass.core.domain.search.service.CandidateSelector.Candidates;
import com.trupass.core.domain.search.service.CandidateSelector.FlightCandidate;
import com.trupass.core.domain.search.service.CandidateSelector.StayCandidate;
import com.trupass.core.global.common.Money;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/**
 * 검색 결과 화면(FE 와이어프레임) 순서를 정한다: 항공 1–3순위, 항공마다 그 일정에 맞춘 숙소 1–3순위. 기본 선택은 항공 1순위 + 그 숙소 1순위다.
 *
 * <p>항공 순위는 요청을 얼마나 지켰는지가 먼저고 가격은 그다음이다.
 *
 * <ol>
 *   <li>요청한 날짜 · 원하는 시간대
 *   <li>가까운 날짜(앞뒤 {@value #MAX_DAY_SHIFT}일 안, 가까운 순) · 원하는 시간대
 *   <li>요청한 날짜 · 시간대 밖
 *   <li>가까운 날짜 · 시간대 밖
 * </ol>
 *
 * 같은 단계 안에서는 예산 안 → 경유 적은 순 → 싼 순 → 짧은 순이다.
 *
 * <p>숙소는 세금 포함 요금만 쓰고, 항공 + 숙소가 예산 안인 곳을 먼저 본다. 평점 1·2위와 남은 곳 중 가장 싼 곳을 고른다. 조건을 풀어야 했으면 그 이유를
 * 안내({@code notes})로 남긴다.
 */
@Component
public class ResultRanker {
  static final int FLIGHT_RANKS = 3;
  static final int STAY_RANKS = 3;
  static final int MAX_DAY_SHIFT = 3;
  static final int MIN_REVIEW_COUNT = CandidateSelector.MIN_REVIEW_COUNT;

  static final String TAG_RECOMMENDED = "RECOMMENDED";
  static final String TAG_CHEAPEST = "CHEAPEST";

  private static final DateTimeFormatter FIT_TIME =
      DateTimeFormatter.ofPattern("M월 d일 a h:mm", Locale.KOREAN);

  private final KrwConverter krw;

  public ResultRanker(KrwConverter krw) {
    this.krw = krw;
  }

  /** 숙소 날짜. 항공 가는 편이 도착한 날 체크인, 오는 편이 출발하는 날 체크아웃. */
  public record StayDates(LocalDate checkin, LocalDate checkout) {
    public int nights() {
      return (int) ChronoUnit.DAYS.between(checkin, checkout);
    }
  }

  /**
   * 순위를 정한 항공 하나(아직 숙소 없음). 숙소는 {@code dates}로 따로 찾는다.
   *
   * @param dayShift 요청한 출발일과의 차이(일). 하루 늦으면 1, 하루 이르면 -1.
   * @param inWindow 원하는 출발 시간대 안인지. 시간대를 말하지 않았으면 true.
   */
  public record FlightPick(
      FlightOffer offer,
      Money priceKrw,
      int dayShift,
      boolean inWindow,
      StayDates dates,
      String fitText) {}

  /**
   * 결과 화면의 항공 한 줄.
   *
   * @param tag {@value #TAG_RECOMMENDED}(1순위) 또는 {@value #TAG_CHEAPEST}(1순위가 아닌데 셋 중 가장 쌈). 없으면
   *     null.
   * @param stays 이 항공 일정에 맞춘 숙소 1–3순위.
   */
  public record RankedFlight(
      int rank,
      String tag,
      String fitText,
      int dayShift,
      FlightCandidate candidate,
      StayDates dates,
      List<RankedStay> stays) {

    String key() {
      return candidate.key();
    }
  }

  /** 항공 하나를 펼쳤을 때 보이는 숙소 한 줄. 일정이 같은 항공끼리는 같은 후보(key)를 쓴다. */
  public record RankedStay(int rank, String tag, StayCandidate candidate, StayDates dates) {
    String key() {
      return candidate.key();
    }
  }

  /**
   * @param flights 1순위부터. 비어 있지 않다.
   * @param notes 조건을 풀었거나 날짜를 넓혔으면 그 이유. 사용자에게 보여 준다.
   * @param widenedDays 결과에 요청일과 다른 날짜 항공이 들어갔으면 그중 가장 먼 날짜 차이(일). 아니면 0.
   */
  public record RankedResults(List<RankedFlight> flights, List<String> notes, int widenedDays) {

    /** AI에게 넘길 후보. 1순위 항공과 일정이 같은 항공들 + 1순위 항공의 숙소들이라 AI가 어떤 조합을 골라도 날짜가 맞는다. 순위 순서대로 넘긴다. */
    Candidates forAgent() {
      RankedFlight top = flights.getFirst();
      return new Candidates(
          flights.stream()
              .filter(f -> f.dates().equals(top.dates()))
              .map(RankedFlight::candidate)
              .toList(),
          top.stays().stream().map(RankedStay::candidate).toList(),
          notes);
    }

    /** 저장할 숙소 후보. 여러 항공에 걸린 후보는 한 번만 넣는다. */
    List<RankedStay> distinctStays() {
      Map<String, RankedStay> byKey = new LinkedHashMap<>();
      for (RankedFlight flight : flights) {
        for (RankedStay stay : flight.stays()) {
          byKey.putIfAbsent(stay.key(), stay);
        }
      }
      return List.copyOf(byKey.values());
    }
  }

  // ---- 항공 ----

  /** 요청을 지킨 항공(원하는 시간대 안, 앞뒤 {@value #MAX_DAY_SHIFT}일 안) 수. 날짜를 더 넓혀 찾을지 정하는 데 쓴다. */
  int matchingFlightCount(List<FlightOffer> offers, SearchCriteria criteria) {
    return (int) dedupe(offers).stream().filter(p -> inWindow(p.offer(), criteria)).count();
  }

  /** 항공 1–{@value #FLIGHT_RANKS}순위. 숙소를 잡을 수 없는 일정(체크아웃이 체크인보다 늦지 않음)과 너무 먼 날짜는 뺀다. */
  List<FlightPick> rankFlights(List<FlightOffer> offers, SearchCriteria criteria) {
    Long budget = criteria.budgetKrw();
    Comparator<FlightPick> order =
        Comparator.comparingInt(ResultRanker::tier)
            .thenComparingInt(p -> Math.abs(p.dayShift()))
            .thenComparing(p -> budget != null && p.priceKrw().amount() > budget)
            .thenComparingInt(p -> totalStops(p.offer()))
            .thenComparingLong(p -> p.priceKrw().amount())
            .thenComparing(p -> CandidateSelector.totalDuration(p.offer()));
    return dedupe(offers).stream()
        .map(p -> toPick(p.offer(), p.priceKrw(), criteria))
        .filter(Objects::nonNull)
        .sorted(order)
        .limit(FLIGHT_RANKS)
        .toList();
  }

  private FlightPick toPick(FlightOffer offer, Money priceKrw, SearchCriteria criteria) {
    List<FlightSlice> slices = offer.slices();
    FlightSlice outbound = slices.getFirst();
    int dayShift =
        (int)
            ChronoUnit.DAYS.between(criteria.departureDate(), outbound.departingAt().toLocalDate());
    if (Math.abs(dayShift) > MAX_DAY_SHIFT) {
      return null;
    }
    StayDates dates =
        new StayDates(
            outbound.arrivingAt().toLocalDate(),
            slices.size() > 1
                ? slices.get(1).departingAt().toLocalDate()
                : criteria.returnDate().plusDays(dayShift));
    if (!dates.checkout().isAfter(dates.checkin())) {
      return null;
    }
    boolean inWindow = inWindow(offer, criteria);
    return new FlightPick(
        offer,
        priceKrw,
        dayShift,
        inWindow,
        dates,
        fitText(outbound.departingAt(), dayShift, inWindow, criteria.departureTimeFrom() != null));
  }

  private static int tier(FlightPick pick) {
    return (pick.inWindow() ? 0 : 2) + (pick.dayShift() == 0 ? 0 : 1);
  }

  /** 예: "요청한 12월 20일 오전 9:10 출발", "요청일보다 하루 늦은 12월 21일 오후 2:30 출발 (원하는 시간대 밖)". */
  static String fitText(
      LocalDateTime departure, int dayShift, boolean inWindow, boolean windowSet) {
    String when = departure.format(FIT_TIME) + " 출발";
    String prefix =
        dayShift == 0
            ? "요청한 "
            : "요청일보다 " + dayWord(Math.abs(dayShift)) + (dayShift < 0 ? " 이른 " : " 늦은 ");
    return prefix + when + (windowSet && !inWindow ? " (원하는 시간대 밖)" : "");
  }

  private static String dayWord(int days) {
    return switch (days) {
      case 1 -> "하루";
      case 2 -> "이틀";
      case 3 -> "사흘";
      default -> days + "일";
    };
  }

  private static boolean inWindow(FlightOffer offer, SearchCriteria criteria) {
    return criteria.departureTimeFrom() == null
        || CandidateSelector.departsWithin(
            offer, criteria.departureTimeFrom(), criteria.departureTimeTo());
  }

  private static int totalStops(FlightOffer offer) {
    return offer.slices().stream().mapToInt(FlightSlice::stops).sum();
  }

  /** 가짜 항공사를 빼고, 같은 비행기 조합이 여러 운임으로 오면 가장 싼 것만 남긴다. */
  private List<PricedFlight> dedupe(List<FlightOffer> offers) {
    Map<String, PricedFlight> cheapest = new LinkedHashMap<>();
    for (FlightOffer offer : offers) {
      if (CandidateSelector.FAKE_AIRLINE.equals(offer.ownerCode())) {
        continue;
      }
      PricedFlight priced = new PricedFlight(offer, krw.toKrw(offer.price()));
      cheapest.merge(
          CandidateSelector.itineraryKey(offer),
          priced,
          (a, b) -> a.priceKrw().amount() <= b.priceKrw().amount() ? a : b);
    }
    return List.copyOf(cheapest.values());
  }

  private record PricedFlight(FlightOffer offer, Money priceKrw) {}

  // ---- 숙소 · 합치기 ----

  /**
   * 항공마다 그 일정의 숙소 1–{@value #STAY_RANKS}순위를 붙이고 key(F1…, S1…)를 단다. 숙소가 하나도 없는 항공은 빼고 순위를 다시 매긴다.
   *
   * @param staysByDates 일정별 숙소 검색 결과. 없는 일정은 숙소가 없는 것으로 본다.
   * @return 항공이 하나도 남지 않으면 {@code flights}가 빈 결과.
   */
  RankedResults assemble(
      List<FlightPick> picks,
      Map<StayDates, List<StayOffer>> staysByDates,
      SearchCriteria criteria) {
    Set<String> notes = new LinkedHashSet<>();
    Map<String, StayCandidate> stayCandidates = new HashMap<>();

    List<FlightPick> kept = new ArrayList<>();
    List<List<StayChoice>> keptStays = new ArrayList<>();
    for (FlightPick pick : picks) {
      List<StayChoice> stays =
          rankStays(
              staysByDates.getOrDefault(pick.dates(), List.of()),
              pick.priceKrw(),
              criteria.budgetKrw(),
              criteria.minReviewScore(),
              notes);
      if (stays.isEmpty()) {
        continue;
      }
      kept.add(pick);
      keptStays.add(stays);
    }
    if (kept.size() < picks.size() && !kept.isEmpty()) {
      notes.add("일정에 맞는 숙소가 없는 항공편은 뺐습니다.");
    }

    int cheapestFlight = cheapestIndex(kept.stream().map(FlightPick::priceKrw).toList());
    List<RankedFlight> flights = new ArrayList<>();
    int widenedDays = 0;
    for (int i = 0; i < kept.size(); i++) {
      FlightPick pick = kept.get(i);
      List<StayChoice> choices = keptStays.get(i);
      int cheapestStay = cheapestIndex(choices.stream().map(StayChoice::priceKrw).toList());

      List<RankedStay> stays = new ArrayList<>();
      for (int j = 0; j < choices.size(); j++) {
        StayChoice choice = choices.get(j);
        StayCandidate candidate =
            stayCandidates.computeIfAbsent(
                pick.dates() + "|" + choice.offer().hotelId(),
                ignored ->
                    new StayCandidate(
                        "S" + (stayCandidates.size() + 1), choice.offer(), choice.priceKrw()));
        stays.add(new RankedStay(j + 1, tag(j, cheapestStay), candidate, pick.dates()));
      }

      flights.add(
          new RankedFlight(
              i + 1,
              tag(i, cheapestFlight),
              pick.fitText(),
              pick.dayShift(),
              new FlightCandidate("F" + (i + 1), pick.offer(), pick.priceKrw()),
              pick.dates(),
              List.copyOf(stays)));
      widenedDays = Math.max(widenedDays, Math.abs(pick.dayShift()));
    }
    if (widenedDays > 0) {
      notes.add("요청한 날짜·시간대에 맞는 항공편이 적어 앞뒤 " + widenedDays + "일 항공편도 함께 골랐습니다.");
    }
    return new RankedResults(List.copyOf(flights), List.copyOf(notes), widenedDays);
  }

  /** 숙소 1–{@value #STAY_RANKS}순위: 평점 1위, 평점 2위, 남은 곳 중 가장 싼 곳. 예산 안(항공 포함)인 곳을 먼저 본다. */
  List<StayChoice> rankStays(
      List<StayOffer> offers,
      Money flightKrw,
      Long budgetKrw,
      Double minReviewScore,
      Set<String> notes) {
    // 세금 별도 요금은 총액 비교가 틀어지므로 뺀다. 같은 호텔이 여러 번 오면 싼 것만 남긴다.
    Map<String, StayChoice> byHotel = new LinkedHashMap<>();
    for (StayOffer offer : offers) {
      if (!offer.taxesIncluded()) {
        continue;
      }
      StayChoice choice = new StayChoice(offer, krw.toKrw(offer.price()));
      byHotel.merge(
          offer.hotelId(),
          choice,
          (a, b) -> a.priceKrw().amount() <= b.priceKrw().amount() ? a : b);
    }
    List<StayChoice> pool = List.copyOf(byHotel.values());

    pool =
        softFilter(
            pool,
            c -> c.offer().reviewCount() != null && c.offer().reviewCount() >= MIN_REVIEW_COUNT,
            "리뷰가 " + MIN_REVIEW_COUNT + "개 이상인 숙소가 없어 리뷰 수 조건 없이 골랐습니다.",
            notes);
    if (minReviewScore != null) {
      double min = minReviewScore;
      pool =
          softFilter(
              pool,
              c -> c.offer().reviewScore() != null && c.offer().reviewScore() >= min,
              "리뷰 점수 " + min + "점 이상인 숙소가 없어 점수 조건 없이 골랐습니다.",
              notes);
    }

    List<StayChoice> preferred = pool;
    List<StayChoice> rest = List.of();
    if (budgetKrw != null && !pool.isEmpty()) {
      long budget = budgetKrw;
      List<StayChoice> within =
          pool.stream().filter(c -> flightKrw.amount() + c.priceKrw().amount() <= budget).toList();
      if (within.isEmpty()) {
        notes.add("항공과 합쳐 예산 안에 드는 숙소가 없어 예산을 넘는 숙소도 골랐습니다.");
      } else {
        preferred = within;
        rest = pool.stream().filter(c -> !within.contains(c)).toList();
      }
    }

    Comparator<StayChoice> byPrice = Comparator.comparingLong(c -> c.priceKrw().amount());
    Comparator<StayChoice> byRating =
        Comparator.comparing(
                (StayChoice c) -> c.offer().reviewScore(),
                Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(byPrice);

    Set<StayChoice> picked = new LinkedHashSet<>();
    preferred.stream().sorted(byRating).limit(2).forEach(picked::add);
    preferred.stream()
        .sorted(byPrice)
        .filter(c -> !picked.contains(c))
        .limit(STAY_RANKS - picked.size())
        .forEach(picked::add);
    rest.stream()
        .sorted(byPrice)
        .limit(Math.max(0, STAY_RANKS - picked.size()))
        .forEach(picked::add);
    return List.copyOf(picked);
  }

  /** 원화 환산값을 붙인 숙소. */
  record StayChoice(StayOffer offer, Money priceKrw) {}

  private static <T> List<T> softFilter(
      List<T> pool, Predicate<T> condition, String noteIfEmpty, Set<String> notes) {
    List<T> filtered = pool.stream().filter(condition).toList();
    if (filtered.isEmpty() && !pool.isEmpty()) {
      notes.add(noteIfEmpty);
      return pool;
    }
    return filtered;
  }

  /**
   * {@value #TAG_CHEAPEST}를 붙일 줄의 순서(0부터). 1순위가 아니면서 가장 싼 첫 줄이다. 1순위가 가장 싸면(같은 값 포함) 붙일 줄이 없어 -1.
   */
  static int cheapestIndex(List<Money> prices) {
    if (prices.isEmpty()) {
      return -1;
    }
    long min = prices.stream().mapToLong(Money::amount).min().orElseThrow();
    if (prices.getFirst().amount() == min) {
      return -1;
    }
    for (int i = 1; i < prices.size(); i++) {
      if (prices.get(i).amount() == min) {
        return i;
      }
    }
    return -1;
  }

  private static String tag(int index, int cheapestIndex) {
    if (index == 0) {
      return TAG_RECOMMENDED;
    }
    return index == cheapestIndex ? TAG_CHEAPEST : null;
  }
}
