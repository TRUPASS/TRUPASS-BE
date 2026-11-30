package com.trupass.core.domain.search.client.composite;

import com.trupass.core.domain.search.client.FlightSearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import java.util.List;

/**
 * 항공 공급사 여러 곳(기본 Duffel + 켜 둔 추가 공급사)을 동시에 불러 결과를 합친다. 같은 편이 여러 곳에서 오면 순위 단계({@code ResultRanker})가
 * 가장 싼 운임만 남긴다.
 *
 * <p>한 곳이 실패해도 나머지 결과로 진행한다. 모두 실패하면 앞 순서 공급사(기본 공급사)의 예외를 던진다.
 */
public class CompositeFlightSearchClient implements FlightSearchClient {
  private final List<FlightSearchClient> clients;

  /**
   * @param clients 기본 공급사가 맨 앞. 비어 있으면 안 된다.
   */
  public CompositeFlightSearchClient(List<FlightSearchClient> clients) {
    if (clients.isEmpty()) {
      throw new IllegalArgumentException("at least one flight search client is required");
    }
    this.clients = List.copyOf(clients);
  }

  @Override
  public List<SearchClientResDTO.FlightOffer> search(SearchClientReqDTO.Flight request) {
    return FanOut.searchAll(
        clients, client -> client.search(request), CompositeFlightSearchClient::name);
  }

  /** 켜진 공급사 이름을 모두 돌려준다. */
  @Override
  public List<String> providerNames() {
    return clients.stream().flatMap(client -> client.providerNames().stream()).distinct().toList();
  }

  private static String name(FlightSearchClient client) {
    List<String> names = client.providerNames();
    return names.isEmpty() ? client.getClass().getSimpleName() : String.join(",", names);
  }
}
