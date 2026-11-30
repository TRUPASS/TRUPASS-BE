package com.trupass.core.domain.place.client;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 웹 근거 검색 엔진 모음. 평소에는 설정으로 고른 {@code primary}를 쓰고, 로컬 비교 API는 이름으로 다른 엔진을 고를 수 있다.
 *
 * @param primary {@code trupass.clients.place-web-search}로 고른 엔진.
 * @param all 만든 엔진 전부(설정이 없어 부를 수 없는 엔진 포함).
 */
public record PlaceWebSearchClients(PlaceWebSearchClient primary, List<PlaceWebSearchClient> all) {

  public PlaceWebSearchClients {
    all = List.copyOf(all);
  }

  /** 이름으로 엔진을 찾는다. 설정이 없는 엔진은 찾지 않는다. */
  public Optional<PlaceWebSearchClient> configured(String engine) {
    if (engine == null || engine.isBlank()) {
      return Optional.of(primary);
    }
    String name = engine.strip().toLowerCase(Locale.ROOT);
    return all.stream()
        .filter(client -> client.engine().equals(name) && client.configured())
        .findFirst();
  }

  /** 지금 부를 수 있는 엔진 이름들. */
  public List<String> configuredEngines() {
    return all.stream()
        .filter(PlaceWebSearchClient::configured)
        .map(PlaceWebSearchClient::engine)
        .toList();
  }
}
