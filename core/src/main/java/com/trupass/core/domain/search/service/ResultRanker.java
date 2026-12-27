package com.trupass.core.domain.search.service;

import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightOffer;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO.FlightSegment;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * 검색 결과 화면(FE 와이어프레임) 순서를 정한다: 추천 항공 1–3순위와 더보기 항공(최대 {@value #MORE_FLIGHTS}건), 항공마다 그 일정에 맞춘 추천 숙소
 * 1–3순위와 더보기 숙소(최대 {@value #MORE_STAYS}곳). 기본 선택은 항공 1순위 + 그 숙소 1순위다.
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
 * 같은 단계 안에서는 예산 안 → 경유 적은 순으로 묶는다. 한 묶음 안에서는 항공사를 번갈아 고른다(항공사마다 가장 나은 편을 한 바퀴, 두 번째 편을 한 바퀴 …). 한
 * 바퀴 안에서는 한국 출발이면 한국 항공사가 띄우는 구간이 많은 일정(왕복 모두 → 한쪽만 → 없음)이 먼저고, 그다음 싼 순 → 짧은 순이다. 항공사는 판매 항공사가 아니라
 * 화면에 보이는 운항 항공사다({@link FlightOffer#displayCarrier()}). 같은 실물 비행기를 여러 편명·운임·공급사로 팔면(공동운항 등) 가장 싼 것
 * 하나만 남긴다. 더보기 항공은 순위·태그 없이 이 순서를 이어 간다.
 *
 * <p>숙소는 세금 포함 요금만 쓰고 먼저 볼 곳을 정한다. 예산을 말했으면 항공 + 숙소가 예산 안인 곳, 말하지 않았으면 가격이 후보 중앙값의 {@value
 * #NO_BUDGET_PRICE_FACTOR}배 이하인 곳이다. 추천은 평점 1·2위와 남은 곳 중 가장 싼 곳이다. 앞 항공들이 추천한 숙소는 빼고 고르고, 모자랄 때만 다시
 * 넣는다. 더보기 숙소는 추천 3곳을 뺀 나머지에서 먼저 볼 곳은 평점 순, 나머지는 싼 순이다. 조건을 풀어야 했으면 그 이유를 안내({@code notes})로 남긴다.
 * 안내는 추천 항공 기준이다.
 */
@Component
public class ResultRanker {
  static final int FLIGHT_RANKS = 3;
  static final int MORE_FLIGHTS = 10;
  static final int STAY_RANKS = 3;
  static final int MORE_STAYS = 7;
  static final int MAX_DAY_SHIFT = 3;

  /** AI에게 넘길 항공 최대 수. 1순위와 일정이 같은 항공만 넘긴다. */
  static final int AGENT_FLIGHTS = 8;

  /** AI에게 추천 · 더보기 숙소에 더해 넘길 취향 숙소 최대 수. */
  static final int TASTE_STAYS = 5;

  static final int MIN_REVIEW_COUNT = CandidateSelector.MIN_REVIEW_COUNT;

  /** 고를 항공 후보 수. 숙소가 없어 빠지는 항공을 감안해 보여 줄 수(추천 + 더보기)의 두 배를 고른다. */
  static final int FLIGHT_PICKS = 2 * (FLIGHT_RANKS + MORE_FLIGHTS);

  /** 예산을 말하지 않았을 때 먼저 볼 숙소의 가격 상한. 후보 가격 중앙값의 몇 배인지. */
  static final int NO_BUDGET_PRICE_FACTOR = 2;

  /**
   * 한국 출발이면 앞에 두는 한국 항공사(IATA 코드). TW는 2026년 9월부터 트리니티항공(옛 티웨이항공)으로 이름만 바뀌었고, WE는 플라이강원을 이은
   * 파라타항공이다.
   */
  static final Set<String> KOREAN_CARRIERS =
      Set.of("KE", "OZ", "7C", "LJ", "TW", "BX", "RS", "ZE", "YP", "RF", "WE");

  static final String TAG_RECOMMENDED = "RECOMMENDED";
  static final String TAG_CHEAPEST = "CHEAPEST";

  /** 추천 숙소 중 평점으로 고르는 곳 수. 나머지는 가장 싼 곳이다. */
  private static final int RATED_STAYS = 2;

  private static final DateTimeFormatter FIT_TIME =
      DateTimeFormatter.ofPattern("M월 d일 a h:mm", Locale.KOREAN);

  private static final Comparator<StayChoice> BY_PRICE =
      Comparator.comparingLong(c -> c.priceKrw().amount());
  private static final Comparator<StayChoice> BY_RATING =
      Comparator.comparing(
              (StayChoice c) -> c.offer().reviewScore(),
              Comparator.nullsLast(Comparator.reverseOrder()))
          .thenComparing(BY_PRICE);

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
   * 순서를 정한 항공 하나(아직 숙소 없음). 숙소는 {@code dates}로 따로 찾는다.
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
   * @param rank 추천은 1–{@value #FLIGHT_RANKS}, 더보기는 그다음 번호다. 더보기 번호는 순위가 아니라 보여 줄 순서다.
   * @param tag 추천 항공에만 붙는다. {@value #TAG_RECOMMENDED}(1순위) 또는 {@value #TAG_CHEAPEST}(1순위가 아닌데 추천 셋
   *     중 가장 쌈). 없으면 null.
   * @param stays 이 항공 일정에 맞춘 추천 숙소 1–{@value #STAY_RANKS}순위.
   * @param moreStays 더보기 숙소(최대 {@value #MORE_STAYS}곳). 번호는 {@value #STAY_RANKS} 다음부터, 태그는 없다. 없으면 빈
   *     목록.
   */
  public record RankedFlight(
      int rank,
      String tag,
      String fitText,
      int dayShift,
      FlightCandidate candidate,
      StayDates dates,
      List<RankedStay> stays,
      List<RankedStay> moreStays) {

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
   * @param flights 추천 항공 1순위부터(최대 {@value #FLIGHT_RANKS}건). 비어 있지 않다.
   * @param moreFlights 더보기 항공(최대 {@value #MORE_FLIGHTS}건). 없으면 빈 목록.
   * @param notes 조건을 풀었거나 날짜를 넓혔으면 그 이유. 사용자에게 보여 준다.
   * @param tasteStays 1순위 항공 일정의 숙소 중 추천 · 더보기에 없지만 취향에 맞는 곳(최대 {@value #TASTE_STAYS}곳). AI에게만 넘기고
   *     결과 화면 순위에는 없다. 없으면 빈 목록.
   * @param widenedDays 결과(더보기 포함)에 요청일과 다른 날짜 항공이 들어갔으면 그중 가장 먼 날짜 차이(일). 아니면 0.
   */
  public record RankedResults(
      List<RankedFlight> flights,
      List<RankedFlight> moreFlights,
      List<StayCandidate> tasteStays,
      List<String> notes,
      int widenedDays) {

    /**
     * AI에게 넘길 후보. 1순위 항공과 일정이 같은 항공(추천 · 더보기, 최대 {@value #AGENT_FLIGHTS}건)과 1순위 항공의 추천 · 더보기 숙소, 취향
     * 숙소다. 일정이 같아 AI가 어떤 조합을 골라도 날짜가 맞는다. 순위 순서대로 넘기고 취향 숙소가 마지막이다.
     */
    Candidates forAgent() {
      RankedFlight top = flights.getFirst();
      return new Candidates(
          allFlights().stream()
              .filter(f -> f.dates().equals(top.dates()))
              .limit(AGENT_FLIGHTS)
              .map(RankedFlight::candidate)
              .toList(),
          Stream.concat(
                  Stream.concat(top.stays().stream(), top.moreStays().stream())
                      .map(RankedStay::candidate),
                  tasteStays.stream())
              .toList(),
          notes);
    }

    /** 저장할 항공. 추천 다음에 더보기. */
    List<RankedFlight> allFlights() {
      return Stream.concat(flights.stream(), moreFlights.stream()).toList();
    }

    /** 저장할 숙소 후보(추천 · 더보기 모두). 여러 항공에 걸린 후보는 한 번만 넣는다. */
    List<RankedStay> distinctStays() {
      Map<String, RankedStay> byKey = new LinkedHashMap<>();
      for (RankedFlight flight : allFlights()) {
        for (RankedStay stay : flight.stays()) {
          byKey.putIfAbsent(stay.key(), stay);
        }
        for (RankedStay stay : flight.moreStays()) {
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

  /**
   * 항공을 보여 줄 순서대로 최대 {@value #FLIGHT_PICKS}개 고른다. 숙소를 잡을 수 없는 일정(체크아웃이 체크인보다 늦지 않음)과 너무 먼 날짜는 뺀다.
   * 앞에서부터 숙소가 있는 항공으로 추천과 더보기를 채운다({@link #assemble}).
   */
  List<FlightPick> rankFlights(List<FlightOffer> offers, SearchCriteria criteria) {
    Long budget = criteria.budgetKrw();
    Comparator<FlightPick> band =
        Comparator.comparingInt(ResultRanker::tier)
            .thenComparingInt(p -> Math.abs(p.dayShift()))
            .thenComparing(p -> budget != null && p.priceKrw().amount() > budget)
            .thenComparingInt(p -> totalStops(p.offer()));
    boolean koreanFirst = "KR".equals(criteria.origin().countryCode());
    Comparator<FlightPick> withinBand =
        Comparator.comparingLong((FlightPick p) -> koreanFirst ? foreignSegments(p.offer()) : 0L)
            .thenComparingLong(p -> p.priceKrw().amount())
            .thenComparing(p -> CandidateSelector.totalDuration(p.offer()));
    List<FlightPick> sorted =
        dedupe(offers).stream()
            .map(p -> toPick(p.offer(), p.priceKrw(), criteria))
            .filter(Objects::nonNull)
            .sorted(band.thenComparing(withinBand))
            .toList();

    List<FlightPick> ordered = new ArrayList<>();
    int start = 0;
    while (start < sorted.size() && ordered.size() < FLIGHT_PICKS) {
      int end = start + 1;
      while (end < sorted.size() && band.compare(sorted.get(start), sorted.get(end)) == 0) {
        end++;
      }
      ordered.addAll(alternateCarriers(sorted.subList(start, end), withinBand));
      start = end;
    }
    return ordered.stream().limit(FLIGHT_PICKS).toList();
  }

  /**
   * 한 묶음 안에서 항공사를 번갈아 놓는다. 항공사마다 가장 나은 편을 한 바퀴, 두 번째 편을 한 바퀴 … 순서이고 한 바퀴 안은 {@code order} 순서다. 같은
   * 항공사 편이 운임 하나로 여러 개 오면(예: Duffel 테스트 데이터의 제주항공) 앞자리를 모두 차지하는 것을 막는다.
   *
   * @param band {@code order}로 이미 정렬된 묶음.
   */
  private static List<FlightPick> alternateCarriers(
      List<FlightPick> band, Comparator<FlightPick> order) {
    Map<String, List<FlightPick>> byCarrier = new LinkedHashMap<>();
    for (FlightPick pick : band) {
      byCarrier.computeIfAbsent(carrierCode(pick.offer()), ignored -> new ArrayList<>()).add(pick);
    }
    List<FlightPick> mixed = new ArrayList<>(band.size());
    for (int round = 0; mixed.size() < band.size(); round++) {
      List<FlightPick> turn = new ArrayList<>();
      for (List<FlightPick> picks : byCarrier.values()) {
        if (round < picks.size()) {
          turn.add(picks.get(round));
        }
      }
      turn.sort(order);
      mixed.addAll(turn);
    }
    return mixed;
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

  /** 원하는 출발 시간대 안인지. 시간대를 말하지 않았으면 true. */
  static boolean inWindow(FlightOffer offer, SearchCriteria criteria) {
    return criteria.departureTimeFrom() == null
        || CandidateSelector.departsWithin(
            offer, criteria.departureTimeFrom(), criteria.departureTimeTo());
  }

  private static int totalStops(FlightOffer offer) {
    return offer.slices().stream().mapToInt(FlightSlice::stops).sum();
  }

  /** 화면에 보이는 항공사 코드. 모르면 빈 문자열. */
  private static String carrierCode(FlightOffer offer) {
    return Objects.requireNonNullElse(offer.displayCarrier().code(), "");
  }

  /**
   * 한국 항공사가 운항하지 않는 구간 수. 한국 출발이면 이 값이 작은 일정(왕복 모두 한국 항공사 → 한쪽만 → 없음)을 앞에 둔다. 가는 편 첫 구간만 보면 한국 항공사로
   * 가서 외국 항공사로 돌아오는 일정도 한국 항공사로 치게 된다. 한 묶음은 경유 수가 같아 구간 수도 같다.
   */
  private static long foreignSegments(FlightOffer offer) {
    return offer.slices().stream()
        .flatMap(slice -> slice.segments().stream())
        .filter(segment ->
            !KOREAN_CARRIERS.contains(Objects.requireNonNullElse(segment.operatorCode(), "")))
        .count();
  }

  /**
   * 가짜 항공사를 빼고, 같은 실물 비행기 조합({@link #physicalKey})이 여러 운임으로 오면 가장 싼 것만 남긴다. 값이 같으면 운항 항공사 편명으로 판 쪽을
   * 남긴다. 먼저 운항 항공사를 주지 않는 공급사의 구간을 다른 offer로 채운다({@link #fillOperators}).
   */
  private List<PricedFlight> dedupe(List<FlightOffer> offers) {
    Map<String, PricedFlight> best = new LinkedHashMap<>();
    for (FlightOffer offer : fillOperators(offers)) {
      if (isFake(offer)) {
        continue;
      }
      Optional<Money> price = krw.tryToKrw(offer.price());
      if (price.isEmpty()) {
        // 환율이 없는 통화는 비교할 수 없어 뺀다.
        continue;
      }
      best.merge(physicalKey(offer), new PricedFlight(offer, price.get()), ResultRanker::cheaper);
    }
    return List.copyOf(best.values());
  }

  private static PricedFlight cheaper(PricedFlight a, PricedFlight b) {
    int byPrice = Long.compare(a.priceKrw().amount(), b.priceKrw().amount());
    if (byPrice != 0) {
      return byPrice < 0 ? a : b;
    }
    return !soldByOperator(a.offer()) && soldByOperator(b.offer()) ? b : a;
  }

  /** 모든 구간을 운항 항공사가 자기 편명으로 파는지(공동운항 편명이 아닌지). */
  private static boolean soldByOperator(FlightOffer offer) {
    return offer.slices().stream()
        .flatMap(slice -> slice.segments().stream())
        .allMatch(s -> s.carrierCode() == null || s.carrierCode().equals(s.operatorCode()));
  }

  /**
   * 실물 비행기 기준 일정 키. 구간마다 운항 항공사 + 출발 시각 + 출발·도착 공항이라, 편명이 다른 공동운항 편이나 다른 공급사가 판 같은 편이 같은 키가 된다.
   *
   * <p>운항 항공사를 모르는 구간은 편명 항공사가 운항한다고 보고({@link FlightSegment#operatorCode}), 그것도 모르면 편명으로 구분한다. 그래서
   * 운항 항공사를 주지 않는 공급사의 공동운항 편은 {@link #fillOperators}로 먼저 채워야 같은 키가 된다. 어느 공급사도 운항 항공사를 주지 않은 공동운항
   * 편은 편명 항공사 기준이라 운항 항공사 편명으로 판 같은 비행기와 합쳐지지 않는다.
   */
  static String physicalKey(FlightOffer offer) {
    StringJoiner key = new StringJoiner("|");
    for (FlightSlice slice : offer.slices()) {
      for (FlightSegment segment : slice.segments()) {
        String operator = segment.operatorCode();
        key.add(
            (operator == null || operator.isBlank() ? segment.flightNumber() : operator)
                + "@"
                + segment.departingAt()
                + " "
                + segment.originAirport()
                + "-"
                + segment.destinationAirport());
      }
    }
    return key.toString();
  }

  /**
   * 운항 항공사를 주지 않는 구간에, 다른 offer가 알려 준 같은 편(편명 · 출발 시각 · 출발 · 도착 공항)의 운항 항공사를 채운다. Kiwi.com은 운항 항공사를
   * 주지 않아서, Duffel이 "JL5256, 운항 대한항공"으로 판 비행기를 Kiwi.com은 "JL5256"으로만 판다. 채우지 않으면 둘이 다른 비행기로 남아 같은
   * 편이 두 번 보이고, Kiwi.com 쪽이 남으면 일본항공으로 보이며 한국 항공사 우선에서도 빠진다.
   *
   * @return 채울 것이 없으면 {@code offers} 그대로. 채운 offer는 운항 항공사만 다른 새 객체다.
   */
  static List<FlightOffer> fillOperators(List<FlightOffer> offers) {
    Map<String, FlightSegment> known = new HashMap<>();
    for (FlightOffer offer : offers) {
      for (FlightSlice slice : offer.slices()) {
        for (FlightSegment segment : slice.segments()) {
          if (hasOperator(segment)) {
            known.putIfAbsent(sameFlightKey(segment), segment);
          }
        }
      }
    }
    if (known.isEmpty()) {
      return offers;
    }
    List<FlightOffer> filled = new ArrayList<>(offers.size());
    for (FlightOffer offer : offers) {
      filled.add(fillOperators(offer, known));
    }
    return filled;
  }

  private static FlightOffer fillOperators(FlightOffer offer, Map<String, FlightSegment> known) {
    boolean changed = false;
    List<FlightSlice> slices = new ArrayList<>(offer.slices().size());
    for (FlightSlice slice : offer.slices()) {
      List<FlightSegment> segments = new ArrayList<>(slice.segments().size());
      for (FlightSegment segment : slice.segments()) {
        FlightSegment source = hasOperator(segment) ? null : known.get(sameFlightKey(segment));
        if (source == null) {
          segments.add(segment);
          continue;
        }
        segments.add(
            new FlightSegment(
                segment.flightNumber(),
                segment.carrierCode(),
                segment.carrierName(),
                source.operatingCarrierCode(),
                source.operatingCarrierName(),
                segment.originAirport(),
                segment.destinationAirport(),
                segment.departingAt(),
                segment.arrivingAt()));
        changed = true;
      }
      slices.add(
          new FlightSlice(
              slice.originAirport(),
              slice.destinationAirport(),
              slice.departingAt(),
              slice.arrivingAt(),
              slice.duration(),
              List.copyOf(segments)));
    }
    if (!changed) {
      return offer;
    }
    return new FlightOffer(
        offer.source(),
        offer.offerId(),
        offer.ownerCode(),
        offer.ownerName(),
        offer.price(),
        offer.expiresAt(),
        List.copyOf(slices),
        offer.checkedBags(),
        offer.fetchedAt());
  }

  private static boolean hasOperator(FlightSegment segment) {
    return segment.operatingCarrierCode() != null && !segment.operatingCarrierCode().isBlank();
  }

  /** 공급사가 달라도 같은 편이면 같은 키. 편명은 모든 공급사가 편명 항공사 코드 + 앞의 0을 뗀 번호로 맞춘다. */
  private static String sameFlightKey(FlightSegment segment) {
    return segment.flightNumber()
        + "@"
        + segment.departingAt()
        + " "
        + segment.originAirport()
        + "-"
        + segment.destinationAirport();
  }

  private static boolean isFake(FlightOffer offer) {
    return CandidateSelector.FAKE_AIRLINE.equals(offer.ownerCode())
        || CandidateSelector.FAKE_AIRLINE.equals(offer.displayCarrier().code());
  }

  private record PricedFlight(FlightOffer offer, Money priceKrw) {}

  // ---- 숙소 · 합치기 ----

  /**
   * 앞에서부터 숙소가 있는 항공으로 추천 {@value #FLIGHT_RANKS}건과 더보기 최대 {@value #MORE_FLIGHTS}건을 채우고, 항공마다 그 일정의
   * 추천 숙소와 더보기 숙소를 붙인다. key(F1…, S1…)도 단다. 숙소가 하나도 없는 항공은 빼고 다음 항공을 올린다.
   *
   * <p>날짜가 같은 항공끼리 숙소를 따로 고르면 늘 같은 숙소가 나온다. 그래서 앞 항공들이 추천한 숙소는 빼고 고르고, 모자랄 때만 다시 넣는다.
   *
   * @param picks {@link #rankFlights} 순서.
   * @param staysByDates 일정별 숙소 검색 결과. 없는 일정은 숙소가 없는 것으로 본다.
   * @param taste 숙소 취향. 취향 숙소를 고르는 데만 쓰고 순위는 바꾸지 않는다.
   * @return 항공이 하나도 남지 않으면 {@code flights}가 빈 결과.
   */
  RankedResults assemble(
      List<FlightPick> picks,
      Map<StayDates, List<StayOffer>> staysByDates,
      SearchCriteria criteria,
      StayTaste taste) {
    Set<String> notes = new LinkedHashSet<>();
    Set<String> shownHotels = new HashSet<>();

    List<FlightPick> kept = new ArrayList<>();
    List<StayRanking> keptStays = new ArrayList<>();
    boolean droppedTop = false;
    for (FlightPick pick : picks) {
      if (kept.size() == FLIGHT_RANKS + MORE_FLIGHTS) {
        break;
      }
      boolean top = kept.size() < FLIGHT_RANKS;
      // 안내는 추천 항공 기준이다. 더보기 항공에서 조건을 푼 이유까지 띄우면 추천 결과 안내로 읽힌다.
      StayRanking stays =
          rankStays(
              staysByDates.getOrDefault(pick.dates(), List.of()),
              pick.priceKrw(),
              criteria.budgetKrw(),
              criteria.minReviewScore(),
              shownHotels,
              top ? notes : new HashSet<>());
      if (stays.top().isEmpty()) {
        droppedTop |= top;
        continue;
      }
      kept.add(pick);
      keptStays.add(stays);
      stays.top().forEach(choice -> shownHotels.add(choice.offer().hotelId()));
    }
    if (droppedTop && !kept.isEmpty()) {
      notes.add("일정에 맞는 숙소가 없는 항공편은 뺐습니다.");
    }

    // 추천 숙소에 key를 먼저 단다. 1순위 항공의 숙소(AI에게 넘기는 후보)가 S1부터 쓴다.
    Map<String, StayCandidate> stayCandidates = new HashMap<>();
    List<List<RankedStay>> topStays = new ArrayList<>();
    for (int i = 0; i < kept.size(); i++) {
      StayDates dates = kept.get(i).dates();
      List<StayChoice> choices = keptStays.get(i).top();
      int cheapestStay = cheapestIndex(choices.stream().map(StayChoice::priceKrw).toList());
      List<RankedStay> stays = new ArrayList<>();
      for (int j = 0; j < choices.size(); j++) {
        stays.add(
            new RankedStay(
                j + 1,
                tag(j, cheapestStay),
                stayCandidate(stayCandidates, dates, choices.get(j)),
                dates));
      }
      topStays.add(List.copyOf(stays));
    }
    List<StayCandidate> tasteStays = List.of();
    List<List<RankedStay>> moreStays = new ArrayList<>();
    for (int i = 0; i < kept.size(); i++) {
      StayDates dates = kept.get(i).dates();
      List<StayChoice> choices = keptStays.get(i).more();
      List<RankedStay> stays = new ArrayList<>();
      for (int j = 0; j < choices.size(); j++) {
        stays.add(
            new RankedStay(
                STAY_RANKS + j + 1,
                null,
                stayCandidate(stayCandidates, dates, choices.get(j)),
                dates));
      }
      moreStays.add(List.copyOf(stays));
      if (i == 0) {
        // 다른 항공의 더보기보다 먼저 key를 단다. agent는 두 자리 key(S99)까지만 받는다.
        tasteStays =
            taste.pick(keptStays.get(i).others(), StayChoice::offer, TASTE_STAYS).stream()
                .map(choice -> stayCandidate(stayCandidates, dates, choice))
                .toList();
      }
    }

    int topCount = Math.min(FLIGHT_RANKS, kept.size());
    int cheapestFlight =
        cheapestIndex(kept.subList(0, topCount).stream().map(FlightPick::priceKrw).toList());
    List<RankedFlight> flights = new ArrayList<>();
    List<RankedFlight> moreFlights = new ArrayList<>();
    int widenedDays = 0;
    for (int i = 0; i < kept.size(); i++) {
      FlightPick pick = kept.get(i);
      boolean top = i < FLIGHT_RANKS;
      RankedFlight flight =
          new RankedFlight(
              i + 1,
              top ? tag(i, cheapestFlight) : null,
              pick.fitText(),
              pick.dayShift(),
              new FlightCandidate("F" + (i + 1), pick.offer(), pick.priceKrw()),
              pick.dates(),
              topStays.get(i),
              moreStays.get(i));
      if (top) {
        flights.add(flight);
      } else {
        moreFlights.add(flight);
      }
      widenedDays = Math.max(widenedDays, Math.abs(pick.dayShift()));
    }
    if (widenedDays > 0) {
      notes.add("요청한 날짜·시간대에 맞는 항공편이 적어 앞뒤 " + widenedDays + "일 항공편도 함께 골랐습니다.");
    }
    return new RankedResults(
        List.copyOf(flights),
        List.copyOf(moreFlights),
        tasteStays,
        List.copyOf(notes),
        widenedDays);
  }

  /** 일정과 호텔이 같으면 같은 후보(key)를 쓴다. 날짜가 다르면 같은 호텔이라도 다른 후보다. */
  private static StayCandidate stayCandidate(
      Map<String, StayCandidate> candidates, StayDates dates, StayChoice choice) {
    return candidates.computeIfAbsent(
        dates + "|" + choice.offer().hotelId(),
        ignored ->
            new StayCandidate("S" + (candidates.size() + 1), choice.offer(), choice.priceKrw()));
  }

  /**
   * 한 항공 일정의 숙소.
   *
   * <p>추천 1–{@value #STAY_RANKS}순위는 평점 1위, 평점 2위, 남은 곳 중 가장 싼 곳이다. 먼저 볼 곳(항공 포함 예산 안, 예산이 없으면 가격이
   * 중앙값의 {@value #NO_BUDGET_PRICE_FACTOR}배 이하)에서 고르고 모자라면 나머지에서 싼 순으로 채운다. 어느 쪽이든 {@code
   * excludedHotels}(앞 항공들이 추천한 숙소)를 빼고 먼저 고르고, 그래도 모자라면 다시 넣는다. 평점 자리 {@value #RATED_STAYS}곳은 추천 목록
   * 전체에서 센다. 새 숙소에서 평점 자리를 쓴 만큼, 다시 넣는 숙소에서는 싼 곳을 고른다.
   *
   * <p>먼저 볼 곳이 다양성보다 앞선다. 예산을 말했든 안 했든, 앞 항공과 겹치지 않으려고 예산을 넘거나 지나치게 비싼 곳을 추천하지는 않는다. 그러면 사용자가 말한
   * 예산이나 가성비를 어기게 되기 때문이다. 겹친 숙소 대신 들어갈 수 있었던 곳은 더보기에 남는다. 숙소는 일정마다 최대 200곳을 찾아서(도쿄는 120곳 안팎), 먼저 볼
   * 곳 안에서도 보통은 겹치지 않게 고를 수 있다.
   *
   * <p>더보기는 추천 3곳을 뺀 나머지 최대 {@value #MORE_STAYS}곳이다. 먼저 볼 곳은 평점 순, 나머지는 싼 순이다.
   *
   * <p>예산을 말했는데 예산 안인 곳이 하나도 없으면 평점 자리 없이 추천과 더보기를 모두 싼 순서로 채운다({@link #overBudget}).
   *
   * @param notes 조건을 풀었으면 그 이유를 넣는다.
   * @return 숙소가 하나도 없으면 둘 다 빈 결과.
   */
  StayRanking rankStays(
      List<StayOffer> offers,
      Money flightKrw,
      Long budgetKrw,
      Double minReviewScore,
      Set<String> excludedHotels,
      Set<String> notes) {
    // 세금 별도 요금은 총액 비교가 틀어지므로 뺀다. 같은 호텔이 여러 번 오면 싼 것만 남긴다.
    Map<String, StayChoice> byHotel = new LinkedHashMap<>();
    for (StayOffer offer : offers) {
      if (!offer.taxesIncluded()) {
        continue;
      }
      Optional<Money> price = krw.tryToKrw(offer.price());
      if (price.isEmpty()) {
        continue;
      }
      StayChoice choice = new StayChoice(offer, price.get());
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
    if (pool.isEmpty()) {
      return new StayRanking(List.of(), List.of(), List.of());
    }

    List<StayChoice> preferred = preferred(pool, flightKrw, budgetKrw);
    if (preferred.isEmpty()) {
      notes.add("항공과 합쳐 예산 안에 드는 숙소가 없어 예산을 넘는 숙소를 싼 순서로 골랐습니다.");
      return overBudget(pool);
    }
    Set<String> preferredHotels = hotelIds(preferred);
    List<StayChoice> rest =
        pool.stream().filter(c -> !preferredHotels.contains(c.offer().hotelId())).toList();

    Predicate<StayChoice> fresh = c -> !excludedHotels.contains(c.offer().hotelId());
    List<StayChoice> top = new ArrayList<>();
    List<StayChoice> freshPreferred =
        ratedThenCheapest(filter(preferred, fresh), STAY_RANKS, RATED_STAYS);
    top.addAll(freshPreferred);
    int ratedLeft = RATED_STAYS - Math.min(RATED_STAYS, freshPreferred.size());
    top.addAll(
        ratedThenCheapest(filter(preferred, fresh.negate()), STAY_RANKS - top.size(), ratedLeft));
    top.addAll(cheapest(filter(rest, fresh), STAY_RANKS - top.size()));
    top.addAll(cheapest(filter(rest, fresh.negate()), STAY_RANKS - top.size()));

    Set<String> topHotels = hotelIds(top);
    Predicate<StayChoice> notTop = c -> !topHotels.contains(c.offer().hotelId());
    List<StayChoice> more =
        Stream.concat(
                preferred.stream().filter(notTop).sorted(BY_RATING),
                rest.stream().filter(notTop).sorted(BY_PRICE))
            .limit(MORE_STAYS)
            .toList();
    // 예산을 말했으면 예산 안에서만 찾는다. 예산이 없으면 비싼 곳도 보되 뒤에 둔다(5성급을 원하면 중앙값의 2배를 넘기 쉽다).
    Set<String> shown = new HashSet<>(topHotels);
    shown.addAll(hotelIds(more));
    List<StayChoice> others =
        Stream.concat(
                preferred.stream().sorted(BY_RATING),
                budgetKrw == null ? rest.stream().sorted(BY_PRICE) : Stream.<StayChoice>empty())
            .filter(c -> !shown.contains(c.offer().hotelId()))
            .toList();
    return new StayRanking(List.copyOf(top), more, others);
  }

  /** 모두 예산을 넘을 때. 예산에 가까운 곳이 먼저 보이도록 추천과 더보기를 모두 싼 순서로 채운다. 앞 항공과 겹쳐도 된다. */
  private static StayRanking overBudget(List<StayChoice> pool) {
    List<StayChoice> byPrice = pool.stream().sorted(BY_PRICE).toList();
    int shown = STAY_RANKS + MORE_STAYS;
    return new StayRanking(
        byPrice.stream().limit(STAY_RANKS).toList(),
        byPrice.stream().skip(STAY_RANKS).limit(MORE_STAYS).toList(),
        byPrice.stream().skip(shown).sorted(BY_RATING).toList());
  }

  /**
   * 먼저 볼 숙소. 예산을 말했으면 항공과 합쳐 예산 안인 곳이고, 그런 곳이 없으면 비어 있다. 예산을 말하지 않았으면 가격이 중앙값의 {@value
   * #NO_BUDGET_PRICE_FACTOR}배 이하인 곳이라, 평점만 보고 지나치게 비싼 곳을 추천하지 않는다.
   */
  private static List<StayChoice> preferred(
      List<StayChoice> pool, Money flightKrw, Long budgetKrw) {
    if (budgetKrw != null) {
      long budget = budgetKrw;
      return pool.stream()
          .filter(c -> flightKrw.amount() + c.priceKrw().amount() <= budget)
          .toList();
    }
    long limit = NO_BUDGET_PRICE_FACTOR * medianPrice(pool);
    List<StayChoice> affordable =
        pool.stream().filter(c -> c.priceKrw().amount() <= limit).toList();
    return affordable.isEmpty() ? pool : affordable;
  }

  private static long medianPrice(List<StayChoice> pool) {
    long[] prices = pool.stream().mapToLong(c -> c.priceKrw().amount()).sorted().toArray();
    int middle = prices.length / 2;
    return prices.length % 2 == 1 ? prices[middle] : (prices[middle - 1] + prices[middle]) / 2;
  }

  /**
   * 평점 높은 곳 최대 {@code ratedSlots}곳, 남은 곳 중 싼 곳 순으로 최대 {@code limit}곳. 평점으로 고른 곳이 앞에 오므로, 고른 곳 중 평점
   * 자리를 쓴 곳은 {@code min(ratedSlots, 결과 수)}곳이다.
   */
  private static List<StayChoice> ratedThenCheapest(
      List<StayChoice> choices, int limit, int ratedSlots) {
    if (limit <= 0) {
      return List.of();
    }
    Set<StayChoice> picked = new LinkedHashSet<>();
    choices.stream().sorted(BY_RATING).limit(Math.min(ratedSlots, limit)).forEach(picked::add);
    choices.stream()
        .sorted(BY_PRICE)
        .filter(c -> !picked.contains(c))
        .limit(limit - picked.size())
        .forEach(picked::add);
    return List.copyOf(picked);
  }

  private static List<StayChoice> cheapest(List<StayChoice> choices, int limit) {
    return limit <= 0 ? List.of() : choices.stream().sorted(BY_PRICE).limit(limit).toList();
  }

  private static List<StayChoice> filter(
      List<StayChoice> choices, Predicate<StayChoice> condition) {
    return choices.stream().filter(condition).toList();
  }

  private static Set<String> hotelIds(List<StayChoice> choices) {
    Set<String> ids = new HashSet<>();
    choices.forEach(c -> ids.add(c.offer().hotelId()));
    return ids;
  }

  /** 원화 환산값을 붙인 숙소. */
  record StayChoice(StayOffer offer, Money priceKrw) {}

  /**
   * 한 항공 일정의 숙소 고르기 결과.
   *
   * @param top 추천 1–{@value #STAY_RANKS}순위.
   * @param more 더보기(최대 {@value #MORE_STAYS}곳).
   * @param others 추천 · 더보기에 없는 나머지. 취향 숙소를 여기서 고른다. 예산을 말했으면 예산 안인 곳만 있다(그런 곳이 하나도 없으면 전부).
   */
  record StayRanking(List<StayChoice> top, List<StayChoice> more, List<StayChoice> others) {}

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
