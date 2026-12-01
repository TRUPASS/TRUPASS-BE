package com.trupass.core.domain.search.client.paid;

import static java.time.Duration.ofHours;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.CachedResponse;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Usage;
import com.trupass.core.global.common.Money;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 유료 항공·숙소 client 감싸개의 저장 형식과 캐시 키를 본다. offer는 합성 데이터다. */
class PaidSearchClientTest {

  static final Policy FLIGHT_POLICY =
      new Policy("ignav", ofHours(6), 800, Integer.MAX_VALUE, 60, Integer.MAX_VALUE);
  static final Policy STAY_POLICY =
      new Policy("serpapi", ofHours(12), Integer.MAX_VALUE, 200, 30, 15);
  static final Instant SAVED_AT = Instant.parse("2026-12-01T00:00:00Z");
  static final Instant FETCHED_AT = Instant.parse("2026-11-30T23:00:00Z");
  static final SearchClientReqDTO.Flight FLIGHT =
      new SearchClientReqDTO.Flight(
          "SEL",
          "OSA",
          LocalDate.of(2026, 12, 20),
          LocalDate.of(2026, 12, 22),
          2,
          null,
          null,
          1,
          true);
  static final SearchClientReqDTO.Stay STAY =
      new SearchClientReqDTO.Stay(
          "Osaka", "JP", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), 2, 8.0, 20, true);

  private final Map<String, CachedResponse> store = new HashMap<>();
  private SearchProviderCallRepository repository;

  @BeforeEach
  void setUp() {
    repository = mock(SearchProviderCallRepository.class);
    willAnswer(inv -> Optional.ofNullable(store.get(inv.<String>getArgument(1))))
        .given(repository)
        .find(any(), anyString());
    willAnswer(
            inv -> {
              store.put(inv.getArgument(1), new CachedResponse(inv.getArgument(2), SAVED_AT));
              return null;
            })
        .given(repository)
        .save(any(), anyString(), anyString());
    given(repository.reserve(any())).willReturn(Optional.of(new Usage(1, 1, 1, 1)));
  }

  @Test
  void 항공과_숙소_offer를_저장했다_꺼내도_같다() {
    SearchClientResDTO.FlightOffer flight = flightOffer();
    FlightSearchClient flightDelegate = mock(FlightSearchClient.class);
    given(flightDelegate.search(FLIGHT)).willReturn(List.of(flight));
    PaidFlightSearchClient flights =
        new PaidFlightSearchClient(flightDelegate, repository, FLIGHT_POLICY, () -> true);

    assertThat(flights.search(FLIGHT)).containsExactly(flight);
    // 두 번째는 저장한 JSON에서 되살린다.
    assertThat(flights.search(FLIGHT)).containsExactly(flight);
    verify(flightDelegate).search(FLIGHT);

    SearchClientResDTO.StayOffer stay = stayOffer();
    StaySearchClient stayDelegate = mock(StaySearchClient.class);
    given(stayDelegate.search(STAY)).willReturn(List.of(stay));
    PaidStaySearchClient stays =
        new PaidStaySearchClient(stayDelegate, repository, STAY_POLICY, () -> true);

    assertThat(stays.search(STAY)).containsExactly(stay);
    List<SearchClientResDTO.StayOffer> cached = stays.search(STAY);
    assertThat(cached).containsExactly(stay);
    assertThat(cached.get(0).refundable()).isNull();
    verify(stayDelegate).search(STAY);
  }

  @Test
  void 키는_요청_날짜_여부와_상관없이_같다() {
    SearchClientReqDTO.Flight widened =
        new SearchClientReqDTO.Flight(
            "SEL",
            "OSA",
            LocalDate.of(2026, 12, 20),
            LocalDate.of(2026, 12, 22),
            2,
            null,
            null,
            1,
            false);
    SearchClientReqDTO.Stay extraStay =
        new SearchClientReqDTO.Stay(
            "Osaka",
            "JP",
            LocalDate.of(2026, 12, 20),
            LocalDate.of(2026, 12, 22),
            2,
            8.0,
            20,
            false);

    assertThat(PaidFlightSearchClient.canonical(widened))
        .isEqualTo(PaidFlightSearchClient.canonical(FLIGHT));
    assertThat(PaidStaySearchClient.canonical(extraStay))
        .isEqualTo(PaidStaySearchClient.canonical(STAY));
    assertThat(PaidCallGate.requestKey(PaidFlightSearchClient.canonical(FLIGHT)))
        .matches("[0-9a-f]{64}");
    assertThat(PaidCallGate.requestKey(PaidStaySearchClient.canonical(STAY)))
        .matches("[0-9a-f]{64}");
  }

  @Test
  void 조건이_하나라도_다르면_키가_다르다() {
    LocalDate dep = LocalDate.of(2026, 12, 20);
    LocalDate ret = LocalDate.of(2026, 12, 22);
    List<SearchClientReqDTO.Flight> flights =
        List.of(
            FLIGHT,
            new SearchClientReqDTO.Flight("ICN", "OSA", dep, ret, 2, null, null, 1, true),
            new SearchClientReqDTO.Flight("SEL", "TYO", dep, ret, 2, null, null, 1, true),
            new SearchClientReqDTO.Flight(
                "SEL", "OSA", dep.plusDays(1), ret, 2, null, null, 1, true),
            new SearchClientReqDTO.Flight(
                "SEL", "OSA", dep, ret.plusDays(1), 2, null, null, 1, true),
            new SearchClientReqDTO.Flight("SEL", "OSA", dep, ret, 3, null, null, 1, true),
            new SearchClientReqDTO.Flight(
                "SEL", "OSA", dep, ret, 2, LocalTime.of(8, 0), null, 1, true),
            new SearchClientReqDTO.Flight(
                "SEL", "OSA", dep, ret, 2, null, LocalTime.of(12, 0), 1, true),
            new SearchClientReqDTO.Flight("SEL", "OSA", dep, ret, 2, null, null, 0, true));
    List<SearchClientReqDTO.Stay> stays =
        List.of(
            STAY,
            new SearchClientReqDTO.Stay("Kyoto", "JP", dep, ret, 2, 8.0, 20, true),
            new SearchClientReqDTO.Stay("Osaka", "US", dep, ret, 2, 8.0, 20, true),
            new SearchClientReqDTO.Stay("Osaka", "JP", dep.plusDays(1), ret, 2, 8.0, 20, true),
            new SearchClientReqDTO.Stay("Osaka", "JP", dep, ret.plusDays(1), 2, 8.0, 20, true),
            new SearchClientReqDTO.Stay("Osaka", "JP", dep, ret, 3, 8.0, 20, true),
            new SearchClientReqDTO.Stay("Osaka", "JP", dep, ret, 2, null, 20, true),
            new SearchClientReqDTO.Stay("Osaka", "JP", dep, ret, 2, 8.0, 30, true));

    Set<String> keys = new HashSet<>();
    flights.forEach(f -> keys.add(PaidCallGate.requestKey(PaidFlightSearchClient.canonical(f))));
    stays.forEach(s -> keys.add(PaidCallGate.requestKey(PaidStaySearchClient.canonical(s))));

    assertThat(keys).hasSize(flights.size() + stays.size());
  }

  @Test
  void 공급사_이름을_그대로_넘긴다() {
    FlightSearchClient flightDelegate = mock(FlightSearchClient.class);
    given(flightDelegate.providerNames()).willReturn(List.of("Ignav"));
    StaySearchClient stayDelegate = mock(StaySearchClient.class);
    given(stayDelegate.providerNames()).willReturn(List.of("Google Hotels(SerpApi)"));

    assertThat(
            new PaidFlightSearchClient(flightDelegate, repository, FLIGHT_POLICY, () -> true)
                .providerNames())
        .containsExactly("Ignav");
    assertThat(
            new PaidStaySearchClient(stayDelegate, repository, STAY_POLICY, () -> true)
                .providerNames())
        .containsExactly("Google Hotels(SerpApi)");
  }

  @Test
  void 숙소도_요청한_날짜가_아니면_공급사를_부르지_않는다() {
    StaySearchClient stayDelegate = mock(StaySearchClient.class);
    SearchClientReqDTO.Stay extraStay =
        new SearchClientReqDTO.Stay(
            "Osaka",
            "JP",
            LocalDate.of(2026, 12, 20),
            LocalDate.of(2026, 12, 22),
            2,
            8.0,
            20,
            false);

    List<SearchClientResDTO.StayOffer> result =
        new PaidStaySearchClient(stayDelegate, repository, STAY_POLICY, () -> true)
            .search(extraStay);

    assertThat(result).isEmpty();
    verify(stayDelegate, never()).search(any());
    verify(repository, never()).reserve(any());
  }

  private static SearchClientResDTO.FlightOffer flightOffer() {
    LocalDateTime out = LocalDateTime.of(2026, 12, 20, 9, 5);
    LocalDateTime back = LocalDateTime.of(2026, 12, 22, 18, 40);
    SearchClientResDTO.FlightSegment go1 =
        new SearchClientResDTO.FlightSegment(
            "KE721",
            "KE",
            "Korean Air",
            "KE",
            "Korean Air",
            "ICN",
            "KIX",
            out,
            out.plusMinutes(105));
    SearchClientResDTO.FlightSegment ret1 =
        new SearchClientResDTO.FlightSegment(
            "JL5208",
            "JL",
            "Japan Airlines",
            "7C",
            "Jeju Air",
            "KIX",
            "NRT",
            back,
            back.plusMinutes(80));
    SearchClientResDTO.FlightSegment ret2 =
        new SearchClientResDTO.FlightSegment(
            "JL5201", "Japan Airlines", "NRT", "ICN", back.plusMinutes(180), back.plusMinutes(330));
    return new SearchClientResDTO.FlightOffer(
        "IGNAV",
        "ignav-offer-1",
        "KE",
        "Korean Air",
        Money.fromDecimal(new java.math.BigDecimal("401.40"), "USD"),
        Instant.parse("2026-12-01T06:00:00Z"),
        List.of(
            new SearchClientResDTO.FlightSlice(
                "ICN", "KIX", out, out.plusMinutes(105), Duration.ofMinutes(105), List.of(go1)),
            new SearchClientResDTO.FlightSlice(
                "KIX",
                "ICN",
                back,
                back.plusMinutes(330),
                Duration.ofMinutes(330),
                List.of(ret1, ret2))),
        null,
        FETCHED_AT);
  }

  private static SearchClientResDTO.StayOffer stayOffer() {
    return new SearchClientResDTO.StayOffer(
        "SERPAPI",
        "ChkI-hotel-1",
        null,
        "Hotel Osaka Bay",
        4,
        8.6,
        1234,
        "1-1 Namba, Osaka",
        34.66,
        135.50,
        null,
        null,
        null,
        null,
        true,
        Money.krw(286_000),
        "https://example.com/photo.jpg",
        null,
        FETCHED_AT);
  }
}
