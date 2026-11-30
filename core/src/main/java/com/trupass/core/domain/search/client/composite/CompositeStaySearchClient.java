package com.trupass.core.domain.search.client.composite;

import com.trupass.core.domain.search.client.StaySearchClient;
import com.trupass.core.domain.search.client.dto.SearchClientReqDTO;
import com.trupass.core.domain.search.client.dto.SearchClientResDTO;
import java.util.List;

/**
 * 숙소 공급사 여러 곳(기본 LiteAPI + 켜 둔 추가 공급사)을 동시에 불러 결과를 합친다. 호텔 id는 공급사마다 달라서 같은 호텔이 두 번 나올 수 있다.
 *
 * <p>한 곳이 실패해도 나머지 결과로 진행한다. 모두 실패하면 앞 순서 공급사(기본 공급사)의 예외를 던진다.
 */
public class CompositeStaySearchClient implements StaySearchClient {
  private final List<StaySearchClient> clients;

  /**
   * @param clients 기본 공급사가 맨 앞. 비어 있으면 안 된다.
   */
  public CompositeStaySearchClient(List<StaySearchClient> clients) {
    if (clients.isEmpty()) {
      throw new IllegalArgumentException("at least one stay search client is required");
    }
    this.clients = List.copyOf(clients);
  }

  @Override
  public List<SearchClientResDTO.StayOffer> search(SearchClientReqDTO.Stay request) {
    return FanOut.searchAll(
        clients, client -> client.search(request), CompositeStaySearchClient::name);
  }

  /** 켜진 공급사 이름을 모두 돌려준다. */
  @Override
  public List<String> providerNames() {
    return clients.stream().flatMap(client -> client.providerNames().stream()).distinct().toList();
  }

  private static String name(StaySearchClient client) {
    List<String> names = client.providerNames();
    return names.isEmpty() ? client.getClass().getSimpleName() : String.join(",", names);
  }
}
