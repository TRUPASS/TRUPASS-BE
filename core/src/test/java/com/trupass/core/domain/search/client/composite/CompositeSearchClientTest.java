package com.trupass.core.domain.search.client.composite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import com.trupass.core.domain.search.exception.SearchErrorCode;
import com.trupass.core.global.apiPayload.exception.GeneralException;
import com.trupass.core.global.common.Money;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** 공급사 여러 곳을 함께 부르는 client. 외부 API 대신 결과를 정해 둔 가짜 공급사를 쓴다. */
class CompositeSearchClientTest {
  private static final SearchClientReqDTO.Flight FLIGHT_REQUEST =
      new SearchClientReqDTO.Flight(
          "SEL", "TYO", LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 1), 2, null, null, 1);
  private static final SearchClientReqDTO.Stay STAY_REQUEST =
      new SearchClientReqDTO.Stay(
          "Tokyo", "JP", LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 1), 2, null, 200);

  @Test
  void 항공_결과를_공급사_순서대로_합친다() {
    CompositeFlightSearchClient client =
        new CompositeFlightSearchClient(
            List.of(
                flights("Duffel(테스트)", () -> List.of(flight("DUFFEL_TEST", "off_1"))),
                flights(
                    "Kiwi.com",
                    () -> List.of(flight("KIWI", "kiwi_1"), flight("KIWI", "kiwi_2")))));

    assertThat(client.search(FLIGHT_REQUEST))
        .extracting(SearchClientResDTO.FlightOffer::offerId)
        .containsExactly("off_1", "kiwi_1", "kiwi_2");
  }

  @Test
  void 한_곳이_실패해도_나머지_결과를_돌려준다() {
    CompositeFlightSearchClient client =
        new CompositeFlightSearchClient(
            List.of(
                flights(
                    "Duffel(테스트)",
                    () -> {
                      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
                    }),
                flights("Kiwi.com", () -> List.of(flight("KIWI", "kiwi_1")))));

    assertThat(client.search(FLIGHT_REQUEST))
        .extracting(SearchClientResDTO.FlightOffer::offerId)
        .containsExactly("kiwi_1");
  }

  @Test
  void 모두_실패하면_기본_공급사의_예외를_던진다() {
    CompositeFlightSearchClient client =
        new CompositeFlightSearchClient(
            List.of(
                flights(
                    "Duffel(테스트)",
                    () -> {
                      throw new GeneralException(SearchErrorCode.SEARCH_TIMEOUT);
                    }),
                flights(
                    "Kiwi.com",
                    () -> {
                      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
                    })));

    assertThatThrownBy(() -> client.search(FLIGHT_REQUEST))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.SEARCH_TIMEOUT);
  }

  @Test
  void 기본_공급사가_실패했는데_나머지도_못_찾았으면_기본_공급사의_예외를_던진다() {
    // 마이리얼트립이 분당 한도로 건너뛰어 빈 결과를 줘도 Duffel 시간 초과를 '못 찾음'으로 바꾸지 않는다
    CompositeFlightSearchClient client =
        new CompositeFlightSearchClient(
            List.of(
                flights(
                    "Duffel(테스트)",
                    () -> {
                      throw new GeneralException(SearchErrorCode.SEARCH_TIMEOUT);
                    }),
                flights("마이리얼트립", List::of)));
    CompositeStaySearchClient stayClient =
        new CompositeStaySearchClient(
            List.of(
                stays(
                    "LiteAPI(샌드박스)",
                    () -> {
                      throw new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED);
                    }),
                stays("마이리얼트립", List::of)));

    assertThatThrownBy(() -> client.search(FLIGHT_REQUEST))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.SEARCH_TIMEOUT);
    assertThatThrownBy(() -> stayClient.search(STAY_REQUEST))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.STAY_SEARCH_FAILED);
  }

  @Test
  void 결과가_없는_공급사가_있어도_실패가_아니다() {
    CompositeFlightSearchClient client =
        new CompositeFlightSearchClient(
            List.of(
                flights("Duffel(테스트)", List::of),
                flights(
                    "Kiwi.com",
                    () -> {
                      throw new GeneralException(SearchErrorCode.FLIGHT_SEARCH_FAILED);
                    })));

    assertThat(client.search(FLIGHT_REQUEST)).isEmpty();
  }

  @Test
  void 공급사를_동시에_부른다() {
    // 둘 다 상대가 불릴 때까지 기다린다. 차례로 부르면 첫 공급사가 기다리다 실패한다.
    CountDownLatch bothCalled = new CountDownLatch(2);
    Supplier<List<SearchClientResDTO.FlightOffer>> waitForOther =
        () -> {
          bothCalled.countDown();
          try {
            if (!bothCalled.await(5, TimeUnit.SECONDS)) {
              throw new IllegalStateException("suppliers were called one by one");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
          }
          return List.of(flight("DUFFEL_TEST", "off_" + bothCalled.getCount()));
        };
    CompositeFlightSearchClient client =
        new CompositeFlightSearchClient(
            List.of(flights("Duffel(테스트)", waitForOther), flights("Kiwi.com", waitForOther)));

    assertThat(client.search(FLIGHT_REQUEST)).hasSize(2);
  }

  @Test
  void 공급사가_하나면_예외를_그대로_던진다() {
    CompositeFlightSearchClient client =
        new CompositeFlightSearchClient(
            List.of(
                flights(
                    "Duffel(테스트)",
                    () -> {
                      throw new GeneralException(SearchErrorCode.SEARCH_NOT_CONFIGURED);
                    })));

    assertThatThrownBy(() -> client.search(FLIGHT_REQUEST))
        .isInstanceOf(GeneralException.class)
        .extracting(e -> ((GeneralException) e).getErrorCode())
        .isEqualTo(SearchErrorCode.SEARCH_NOT_CONFIGURED);
  }

  @Test
  void 공급사_이름은_켜진_공급사를_모두_중복_없이_준다() {
    CompositeFlightSearchClient flightClient =
        new CompositeFlightSearchClient(
            List.of(
                flights("Duffel(테스트)", List::of),
                flights("Kiwi.com", List::of),
                flights("Kiwi.com", List::of)));
    CompositeStaySearchClient stayClient =
        new CompositeStaySearchClient(
            List.of(stays("LiteAPI(샌드박스)", List::of), stays("마이리얼트립", List::of)));

    assertThat(flightClient.providerNames()).containsExactly("Duffel(테스트)", "Kiwi.com");
    assertThat(stayClient.providerNames()).containsExactly("LiteAPI(샌드박스)", "마이리얼트립");
  }

  @Test
  void 숙소도_한_곳이_실패하면_나머지_결과로_진행한다() {
    CompositeStaySearchClient client =
        new CompositeStaySearchClient(
            List.of(
                stays("LiteAPI(샌드박스)", () -> List.of(stay("LITEAPI_SANDBOX", "lp1"))),
                stays(
                    "마이리얼트립",
                    () -> {
                      throw new GeneralException(SearchErrorCode.STAY_SEARCH_FAILED);
                    })));

    assertThat(client.search(STAY_REQUEST))
        .extracting(SearchClientResDTO.StayOffer::hotelId)
        .containsExactly("lp1");
  }

  @Test
  void 공급사가_없으면_만들_수_없다() {
    assertThatThrownBy(() -> new CompositeFlightSearchClient(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new CompositeStaySearchClient(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // ---- 가짜 공급사 ----

  private static FlightSearchClient flights(
      String name, Supplier<List<SearchClientResDTO.FlightOffer>> result) {
    return new FlightSearchClient() {
      @Override
      public List<SearchClientResDTO.FlightOffer> search(SearchClientReqDTO.Flight request) {
        return result.get();
      }

      @Override
      public List<String> providerNames() {
        return List.of(name);
      }
    };
  }

  private static StaySearchClient stays(
      String name, Supplier<List<SearchClientResDTO.StayOffer>> result) {
    return new StaySearchClient() {
      @Override
      public List<SearchClientResDTO.StayOffer> search(SearchClientReqDTO.Stay request) {
        return result.get();
      }

      @Override
      public List<String> providerNames() {
        return List.of(name);
      }
    };
  }

  private static SearchClientResDTO.FlightOffer flight(String source, String offerId) {
    return new SearchClientResDTO.FlightOffer(
        source, offerId, "KE", "Korean Air", Money.krw(300_000), null, List.of(), 1);
  }

  private static SearchClientResDTO.StayOffer stay(String source, String hotelId) {
    return new SearchClientResDTO.StayOffer(
        source,
        hotelId,
        "rate_" + hotelId,
        "Hotel " + hotelId,
        4,
        8.6,
        120,
        "Tokyo",
        null,
        null,
        "Double",
        "RO",
        "Room Only",
        true,
        true,
        Money.krw(200_000),
        null,
        null);
  }
}
