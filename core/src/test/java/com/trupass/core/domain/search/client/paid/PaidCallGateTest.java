package com.trupass.core.domain.search.client.paid;

import static java.time.Duration.ofHours;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.CachedResponse;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Policy;
import com.trupass.core.domain.search.repository.SearchProviderCallRepository.Usage;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

/** 유료 호출 문지기(캐시·한도·단일 호출)를 저장소 mock으로 본다. offer는 합성 데이터다. */
class PaidCallGateTest {

  static final Policy POLICY =
      new Policy("ignav", ofHours(6), 800, Integer.MAX_VALUE, 60, Integer.MAX_VALUE);
  static final SearchClientReqDTO.Flight REQUEST =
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
  static final Instant SAVED_AT = Instant.parse("2026-12-01T00:00:00Z");
  static final String KEY = PaidCallGate.requestKey(PaidFlightSearchClient.canonical(REQUEST));
  static final JsonMapper JSON = JsonMapper.builder().build();

  private final Map<String, CachedResponse> store = new ConcurrentHashMap<>();
  private final AtomicInteger finds = new AtomicInteger();
  private SearchProviderCallRepository repository;
  private FlightSearchClient delegate;

  @BeforeEach
  void setUp() {
    repository = mock(SearchProviderCallRepository.class);
    delegate = mock(FlightSearchClient.class);
    willAnswer(
            inv -> {
              finds.incrementAndGet();
              return Optional.ofNullable(store.get(inv.<String>getArgument(1)));
            })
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

  private PaidFlightSearchClient client() {
    return client(true);
  }

  private PaidFlightSearchClient client(boolean available) {
    return new PaidFlightSearchClient(delegate, repository, POLICY, () -> available);
  }

  @Test
  void 캐시에_있으면_공급사를_부르지_않고_저장한_조회_시각을_붙인다() {
    cache(List.of(offer("A", null), offer("B", null)));

    List<SearchClientResDTO.FlightOffer> result = client().search(REQUEST);

    verify(delegate, never()).search(any());
    verify(repository, never()).reserve(any());
    assertThat(result).hasSize(2);
    assertThat(result).extracting(SearchClientResDTO.FlightOffer::fetchedAt).containsOnly(SAVED_AT);
  }

  @Test
  void 캐시가_없으면_한도를_잡고_부른_뒤_빈_결과도_저장한다() {
    given(delegate.search(REQUEST)).willReturn(List.of());

    List<SearchClientResDTO.FlightOffer> result = client().search(REQUEST);

    assertThat(result).isEmpty();
    InOrder order = inOrder(repository, delegate);
    order.verify(repository).reserve(POLICY);
    order.verify(delegate).search(REQUEST);
    order.verify(repository).save(POLICY, KEY, "[]");
  }

  @Test
  void 회차보다_먼저_저장한_응답은_쓰지_않고_같은_회차에_저장한_응답은_다시_쓴다() {
    cache(List.of(offer("OLD", null)));
    SearchClientReqDTO.Flight next = since(SAVED_AT.plusSeconds(1));
    given(delegate.search(next)).willReturn(List.of(offer("NEW", null)));
    assertThat(client().search(next)).isEqualTo(List.of(offer("NEW", null)));
    verify(repository).reserve(any());

    // 저장소 mock은 언제나 SAVED_AT에 저장한다.
    SearchClientReqDTO.Flight same = since(SAVED_AT);
    assertThat(client().search(same)).hasSize(1);
    verify(delegate, never()).search(same);
  }

  private static SearchClientReqDTO.Flight since(Instant freshSince) {
    return new SearchClientReqDTO.Flight(
        REQUEST.originCityCode(),
        REQUEST.destinationCityCode(),
        REQUEST.departureDate(),
        REQUEST.returnDate(),
        REQUEST.adults(),
        null,
        null,
        REQUEST.maxConnections(),
        true,
        freshSince);
  }

  @Test
  void 한도가_없으면_부르지_않고_빈_목록을_돌려준다() {
    given(repository.reserve(any())).willReturn(Optional.empty());

    List<SearchClientResDTO.FlightOffer> result = client().search(REQUEST);

    assertThat(result).isEmpty();
    verify(delegate, never()).search(any());
    verify(repository, never()).save(any(), anyString(), anyString());
  }

  @Test
  void 공급사가_실패하면_저장하지_않고_예외를_그대로_던진다() {
    GeneralException failure = new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
    given(delegate.search(REQUEST)).willThrow(failure);

    assertThatThrownBy(() -> client().search(REQUEST)).isSameAs(failure);
    verify(repository, never()).save(any(), anyString(), anyString());
  }

  @Test
  void 요청한_날짜가_아니면_캐시만_보고_공급사를_부르지_않는다() {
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

    List<SearchClientResDTO.FlightOffer> result = client().search(widened);

    assertThat(result).isEmpty();
    verify(repository).find(POLICY, KEY);
    verify(repository, never()).reserve(any());
    verify(delegate, never()).search(any());
  }

  @Test
  void 같은_요청이_동시에_오면_공급사를_한_번만_부른다() throws Exception {
    // 조회 시각이 저장 시각보다 이르면 캐시에서 꺼내도 같은 값이라, 늦게 온 스레드가 캐시를 읽어도 결과가 같다.
    List<SearchClientResDTO.FlightOffer> fares =
        List.of(offer("A", SAVED_AT.minus(ofHours(1))), offer("B", SAVED_AT.minus(ofHours(1))));
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    willAnswer(
            inv -> {
              entered.countDown();
              assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
              return fares;
            })
        .given(delegate)
        .search(REQUEST);
    PaidFlightSearchClient client = client();
    CountDownLatch start = new CountDownLatch(1);

    List<Future<List<SearchClientResDTO.FlightOffer>>> futures = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 5; i++) {
        futures.add(
            pool.submit(() -> {
              start.await();
              return client.search(REQUEST);
            }));
      }
      start.countDown();
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      // 다섯 스레드가 모두 캐시를 한 번 보고(+ 대표의 재확인 1회) 대기열에 붙을 때까지 기다린다.
      long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (finds.get() < 6 && System.nanoTime() < deadline) {
        Thread.onSpinWait();
      }
      release.countDown();
      for (Future<List<SearchClientResDTO.FlightOffer>> future : futures) {
        assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo(fares);
      }
    }
    verify(delegate, times(1)).search(any());
    verify(repository, times(1)).reserve(any());
  }

  @Test
  void 저장소가_실패하면_부르지_않고_빈_목록을_돌려준다() {
    willThrow(new DataAccessResourceFailureException("down"))
        .given(repository)
        .find(any(), anyString());

    List<SearchClientResDTO.FlightOffer> result = client().search(REQUEST);

    assertThat(result).isEmpty();
    verify(delegate, never()).search(any());
    verify(repository, never()).reserve(any());
  }

  @Test
  void 저장이_실패해도_받은_결과는_돌려준다() {
    List<SearchClientResDTO.FlightOffer> fares = List.of(offer("A", null));
    given(delegate.search(REQUEST)).willReturn(fares);
    willThrow(new DataAccessResourceFailureException("down"))
        .given(repository)
        .save(any(), anyString(), anyString());

    assertThat(client().search(REQUEST)).isEqualTo(fares);
  }

  @Test
  void 저장한_응답을_읽지_못하면_없는_것으로_본다() {
    store.put(KEY, new CachedResponse("not json", SAVED_AT));
    List<SearchClientResDTO.FlightOffer> fares = List.of(offer("A", null));
    given(delegate.search(REQUEST)).willReturn(fares);

    assertThat(client().search(REQUEST)).isEqualTo(fares);
    verify(repository).reserve(POLICY);
    verify(delegate, times(1)).search(REQUEST);
  }

  @Test
  void 공급사가_준_조회_시각이_더_이르면_그대로_둔다() {
    Instant earlier = SAVED_AT.minus(ofHours(1));
    cache(List.of(offer("A", earlier)));

    List<SearchClientResDTO.FlightOffer> result = client().search(REQUEST);

    assertThat(result)
        .extracting(SearchClientResDTO.FlightOffer::fetchedAt)
        .containsExactly(earlier);
  }

  @Test
  void 공급사가_꺼져_있으면_한도를_쓰지_않는다() {
    List<SearchClientResDTO.FlightOffer> result = client(false).search(REQUEST);

    assertThat(result).isEmpty();
    verify(repository, never()).reserve(any());
    verify(delegate, never()).search(any());
  }

  private void cache(List<SearchClientResDTO.FlightOffer> offers) {
    store.put(KEY, new CachedResponse(JSON.writeValueAsString(offers), SAVED_AT));
  }

  private static SearchClientResDTO.FlightOffer offer(String id, Instant fetchedAt) {
    LocalDateTime out = LocalDateTime.of(2026, 12, 20, 9, 0);
    LocalDateTime back = LocalDateTime.of(2026, 12, 22, 18, 0);
    SearchClientResDTO.FlightSegment go =
        new SearchClientResDTO.FlightSegment(
            "7C1301", "Jeju Air", "ICN", "KIX", out, out.plusMinutes(110));
    SearchClientResDTO.FlightSegment ret =
        new SearchClientResDTO.FlightSegment(
            "7C1302", "Jeju Air", "KIX", "ICN", back, back.plusMinutes(120));
    return new SearchClientResDTO.FlightOffer(
        "IGNAV",
        id,
        "7C",
        "Jeju Air",
        Money.krw(312_000),
        null,
        List.of(
            new SearchClientResDTO.FlightSlice(
                "ICN", "KIX", out, out.plusMinutes(110), Duration.ofMinutes(110), List.of(go)),
            new SearchClientResDTO.FlightSlice(
                "KIX", "ICN", back, back.plusMinutes(120), Duration.ofMinutes(120), List.of(ret))),
        1,
        fetchedAt);
  }
}
